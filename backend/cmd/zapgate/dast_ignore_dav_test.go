package main

import "testing"

// Issue #3659: ZAP plugin 10105 flags the Basic challenge on the seeded
// PROPFIND of /carddav/ because the CI stack is plain HTTP. DAV clients only
// speak Basic, so zap/dast.ignore accepts it for the DAV mounts and nowhere
// else. This reads the real file so the entry cannot silently rot.
func TestRepoIgnoreList_AcceptsBasicChallengeOnDAVMountsOnly(t *testing.T) {
	rules, err := readIgnoreList("../../../zap/dast.ignore")
	if err != nil {
		t.Fatalf("readIgnoreList: %v", err)
	}
	alert := func(uri string) zapAlert {
		return zapAlert{PluginID: "10105", RiskCode: "2", Instances: []zapInstance{{URI: uri}}}
	}
	for _, uri := range []string{
		"http://localhost:7300/carddav/",
		"http://localhost:7300/caldav/",
	} {
		if _, ok := matchIgnore(rules, alert(uri)); !ok {
			t.Errorf("10105 on %s must be accepted", uri)
		}
	}
	for _, uri := range []string{
		"http://localhost:7300/api/v1/login",
		"http://localhost:7300/carddav-evil",
	} {
		if _, ok := matchIgnore(rules, alert(uri)); ok {
			t.Errorf("10105 on %s must stay a gate failure", uri)
		}
	}
}
