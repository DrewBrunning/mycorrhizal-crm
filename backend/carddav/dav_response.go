package carddav

// Response post-processing for two things go-webdav v0.7.0 gets wrong or
// omits (issue #3438):
//
//   - It lists current-user-privilege-set for the address book but reports it
//     as missing (404 propstat) on every address object. Real clients (macOS
//     Contacts among them) read the per-card privileges to decide whether a
//     card is editable. rewritePrivilegeSets moves the property into the 200
//     propstat of each card the caller was actually served.
//   - It answers every successful PUT with 201 (a TODO in its source says 204
//     is due when the resource already existed). RFC 4918 §9.7.2 / RFC 9110
//     §9.3.4: a replace is 200 or 204, a create is 201.
//
// Neither changes who can read or write what: the privilege rewrite only ever
// touches cards of the caller's own address book that the backend served (so
// ADR 0041 sync scope and the #3280 path-principal check have already run: an
// out-of-scope or foreign card is a 404 response with no propstat to move),
// and PUT status is decided after the backend has accepted the write.

import (
	"bytes"
	"context"
	"encoding/xml"
	"net/http"
	"path"
	"strconv"
	"strings"
)

const davNS = "DAV:"

type putOutcomeKey struct{}

// putOutcome is filled in by PutAddressObject so the handler can tell a replace
// from a create after go-webdav has already chosen 201.
type putOutcome struct{ replaced bool }

func markPutReplaced(ctx context.Context) {
	if o, ok := ctx.Value(putOutcomeKey{}).(*putOutcome); ok {
		o.replaced = true
	}
}

// davResponseWriter buffers the body of a multistatus response (so it can be
// rewritten) and downgrades a PUT's 201 to 204 for a replace.
type davResponseWriter struct {
	http.ResponseWriter
	method   string
	outcome  *putOutcome
	buffered bool
	status   int
	body     bytes.Buffer
}

func (w *davResponseWriter) WriteHeader(code int) {
	if w.status != 0 {
		return
	}
	if w.method == http.MethodPut && code == http.StatusCreated && w.outcome != nil && w.outcome.replaced {
		code = http.StatusNoContent
	}
	w.status = code
	if w.buffered {
		return // written by finish, once the body is rewritten
	}
	w.ResponseWriter.WriteHeader(code)
}

func (w *davResponseWriter) Write(p []byte) (int, error) {
	if w.status == 0 {
		w.WriteHeader(http.StatusOK)
	}
	if w.buffered {
		return w.body.Write(p)
	}
	return w.ResponseWriter.Write(p)
}

// finish flushes a buffered response, rewriting a 207 body.
func (w *davResponseWriter) finish(ownCollection string) {
	if !w.buffered || w.status == 0 {
		return
	}
	out := w.body.Bytes()
	if w.status == http.StatusMultiStatus {
		if rewritten, ok := rewritePrivilegeSets(out, ownCollection); ok {
			out = rewritten
		}
	}
	w.ResponseWriter.Header().Set("Content-Length", strconv.Itoa(len(out)))
	w.ResponseWriter.WriteHeader(w.status)
	_, _ = w.ResponseWriter.Write(out)
}

// wrapDAVResponse returns the writer to hand to go-webdav and a finisher.
func wrapDAVResponse(rw http.ResponseWriter, r *http.Request, ownCollection string) (*davResponseWriter, *http.Request) {
	w := &davResponseWriter{ResponseWriter: rw, method: r.Method}
	switch r.Method {
	case http.MethodPut:
		w.outcome = &putOutcome{}
		r = r.WithContext(context.WithValue(r.Context(), putOutcomeKey{}, w.outcome))
	case "PROPFIND", "REPORT":
		w.buffered = true
	}
	return w, r
}

// xmlNode is a minimal element tree (the multistatus is element-only, with text
// only in leaves) that round-trips through encoding/xml.
type xmlNode struct {
	name     xml.Name
	attrs    []xml.Attr
	text     string
	children []*xmlNode
}

func parseXML(data []byte) (*xmlNode, bool) {
	dec := xml.NewDecoder(bytes.NewReader(data))
	var stack []*xmlNode
	var root *xmlNode
	for {
		tok, err := dec.Token()
		if err != nil {
			return root, root != nil && len(stack) == 0
		}
		switch t := tok.(type) {
		case xml.StartElement:
			n := &xmlNode{name: t.Name}
			for _, a := range t.Attr {
				if a.Name.Space == "xmlns" || (a.Name.Space == "" && a.Name.Local == "xmlns") {
					continue // re-emitted from the element's resolved namespace
				}
				n.attrs = append(n.attrs, a)
			}
			if len(stack) > 0 {
				p := stack[len(stack)-1]
				p.children = append(p.children, n)
			} else {
				root = n
			}
			stack = append(stack, n)
		case xml.EndElement:
			stack = stack[:len(stack)-1]
		case xml.CharData:
			if len(stack) > 0 {
				stack[len(stack)-1].text += string(t)
			}
		}
	}
}

func (n *xmlNode) encode(enc *xml.Encoder) error {
	if err := enc.EncodeToken(xml.StartElement{Name: n.name, Attr: n.attrs}); err != nil {
		return err
	}
	if len(n.children) == 0 && n.text != "" {
		if err := enc.EncodeToken(xml.CharData(n.text)); err != nil {
			return err
		}
	}
	for _, c := range n.children {
		if err := c.encode(enc); err != nil {
			return err
		}
	}
	return enc.EncodeToken(xml.EndElement{Name: n.name})
}

func (n *xmlNode) child(space, local string) *xmlNode {
	for _, c := range n.children {
		if c.name.Space == space && c.name.Local == local {
			return c
		}
	}
	return nil
}

func dav(local string, children ...*xmlNode) *xmlNode {
	return &xmlNode{name: xml.Name{Space: davNS, Local: local}, children: children}
}

// readWritePrivilegeSet is the shape go-webdav emits for the address book
// itself, so the cards agree with their collection.
func readWritePrivilegeSet() *xmlNode {
	return dav("current-user-privilege-set", dav("privilege", dav("read"), dav("write")))
}

// rewritePrivilegeSets moves current-user-privilege-set out of the 404 propstat
// and into the 200 propstat of each address-object response under
// ownCollection. It reports false (leave the body alone) on anything it does
// not understand.
func rewritePrivilegeSets(body []byte, ownCollection string) ([]byte, bool) {
	// Most multistatus bodies (address-data listings) never mention the
	// property; skip the parse for them.
	if !bytes.Contains(body, []byte("current-user-privilege-set")) {
		return nil, false
	}
	root, ok := parseXML(body)
	if !ok || root.name.Space != davNS || root.name.Local != "multistatus" {
		return nil, false
	}
	changed := false
	for _, resp := range root.children {
		if resp.name.Space != davNS || resp.name.Local != "response" {
			continue
		}
		href := resp.child(davNS, "href")
		if href == nil || !isOwnCard(strings.TrimSpace(href.text), ownCollection) {
			continue
		}
		var ok200, missing *xmlNode // the 200 propstat, and the one carrying the property as missing
		var missingProp *xmlNode
		for _, ps := range resp.children {
			if ps.name.Space != davNS || ps.name.Local != "propstat" {
				continue
			}
			status, prop := ps.child(davNS, "status"), ps.child(davNS, "prop")
			if status == nil || prop == nil {
				continue
			}
			switch {
			case strings.Contains(status.text, " 200 "):
				ok200 = ps
			case strings.Contains(status.text, " 404 ") && prop.child(davNS, "current-user-privilege-set") != nil:
				missing, missingProp = ps, prop
			}
		}
		if missing == nil {
			continue
		}
		if ok200 == nil {
			ok200 = dav("propstat", dav("prop"), dav("status"))
			ok200.child(davNS, "status").text = "HTTP/1.1 200 OK"
			resp.children = append(resp.children, ok200)
		}
		prop200 := ok200.child(davNS, "prop")
		if prop200.child(davNS, "current-user-privilege-set") == nil {
			prop200.children = append(prop200.children, readWritePrivilegeSet())
		}
		kept := missingProp.children[:0]
		for _, c := range missingProp.children {
			if c.name.Space != davNS || c.name.Local != "current-user-privilege-set" {
				kept = append(kept, c)
			}
		}
		missingProp.children = kept
		if len(kept) == 0 {
			rest := resp.children[:0]
			for _, c := range resp.children {
				if c != missing {
					rest = append(rest, c)
				}
			}
			resp.children = rest
		}
		changed = true
	}
	if !changed {
		return nil, false
	}
	var out bytes.Buffer
	out.WriteString(xml.Header)
	enc := xml.NewEncoder(&out)
	if err := root.encode(enc); err != nil {
		return nil, false
	}
	if err := enc.Flush(); err != nil {
		return nil, false
	}
	return out.Bytes(), true
}

// isOwnCard reports whether href is a .vcf resource directly inside the
// caller's own address book collection.
func isOwnCard(href, ownCollection string) bool {
	return strings.HasSuffix(href, ".vcf") && path.Dir(href)+"/" == ownCollection
}
