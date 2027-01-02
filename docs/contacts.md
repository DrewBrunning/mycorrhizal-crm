---
title: Contacts
parent: Using Mycorrhizal
nav_order: 1
description: Find, add and organise the people in your Mycorrhizal CRM.
---

# Contacts

Contacts are the people you keep track of. Everything else (notes, activities, relationships, occasions) hangs off a contact.

![The Contacts page with search, count-bearing filter pills and the contact list](assets/screenshots/contacts-list.png)

## Find a contact

Open **Contacts** in the sidebar. Type in **Search contacts** to narrow the list. You can also:

- pick **Filter by circle** to show one group of people,
- change **Sort**,
- use the **All**, **Favourites** and **Has contact info** pills above the list (shortcuts for the same two filters); each shows how many contacts match, and **All** clears both,
- turn on **Show favourites** to see only starred contacts,
- turn on **Only with contact info** to hide contacts with no email, phone or address,
- turn on **Show archived** to see contacts you have archived.

The search box at the top of the sidebar (**Ctrl K**) looks through contacts, notes, activities and organisations, places and pets together.

Search also finds **custom-field values**. Search for a detail you remember, such as a school, a diet or a date. The result names the field that matched, with a short excerpt. Custom-field sensitivity still applies:

- a **normal** field matches with an excerpt of the value;
- a **private** field matches only where private data is allowed: your own organisations, places and pets, or the API or an MCP assistant when you ask for sensitive data. The result then names the field but never shows the value. Elsewhere, including contact search in the web app, a private value does not match;
- a **secret** field never matches.

### Saved views

When you have a search, filter or sort you use often, choose **Save view** next to **Saved views** and give it a name. Choose the view's name to apply it again. Each view's menu has **Rename** and **Delete**; deleting a view does not affect your contacts. If a view's circle has since been deleted, the view still opens and says the circle was left out. Saved views are kept on the server for your account and are not part of an account bundle.

### List, Network and Map

The switcher at the top of the page moves between the contact **List**, the [Network](relationships.html) graph and the [Map](map.html).

## Add a contact

1. On **Contacts**, choose **Add contact**.
2. Enter at least a first and last name. You can add the rest later.
3. Save.

To bring in many people at once, see [Importing contacts](importing.html).

## A contact's page

Choose a contact in the list to open it.

![A contact's page with its header, tabs and details](assets/screenshots/contact-detail.png)

- The **header** shows the contact's name, a star to mark a favourite, and their circles and tags. The badge next to the name (for example *Healthy*) shows how you are doing against the contact rhythm you set for them; see **Cadence & follow-up** below.
- The buttons at the top right are **Stay in touch**, **Prep view**, **Share contact** and **More**.
- The tabs organise the rest: **Overview**, **Skills & interests**, **Work**, **Organisations, places & pets**, **People**, **Timeline**, **Cadence & follow-up**, **Data verification**, **Gifts** and **Occasions**.
- **Overview** holds the basic details (birthday, phone, email, address and more). Use **Customise fields** to choose which fields appear; fields you hide keep their data. [Settings](settings.html#contact-fields-and-hide-empty-fields) explains the same choice for all contacts.
- To set a profile picture, choose the contact's photo (or initials) at the top left. You can browse for a file, drag one in, fetch an image from a URL or choose one from Immich. You can also paste a screenshot or a copied image while the dialog is open; it goes straight to cropping. Pasting text, or pasting into the URL field, works as before.
- Phone numbers that start with **+** are shown in international format, and addresses use their country's line order. The country field is a searchable list that still accepts any text.

## Organise contacts

- **Circles** group people (for example "Family" or "Book club"). **Tags** are lighter labels. Manage both under **Circles & Tags**.
- **Households** group the people (and pets) who share a home; see [Relationships](relationships.html#households).
- Select several contacts with the checkboxes in the list to act on them together.
- **Review duplicates** (on the Contacts page) helps you find and merge two records for the same person.

## Share a contact

**Share contact** on a contact's page shares it with another user on the same server, who chooses whether to accept. Pick the **Kind of share**: a **One-time copy** sends a snapshot of the contact as it is now, and a **Standing share** gives read-only, live access you can revoke at any time. Revoking stops future access but cannot take back what was already seen. Private and secret items are never shared. Shares are managed under **Settings**: **Shares** for one-time copies, and **Shared with Me** and **Shared by Me** for standing shares.

## Export a contact as Markdown

**More** on a contact's page offers **Export as Markdown** (downloads a `.md` file) and **Copy as Markdown** (puts the same text on the clipboard). On Android, the contact's Export menu has **Share as Markdown** and **Save as Markdown**. The document is one readable page about the person, in your language. It covers their names, details, custom fields, relationships, timeline, reminders, gifts and the names of their attachments. It is meant for handing to another person or pasting into an assistant.

Private and secret details are left out of the web and Android exports. To include them, use the API: `GET /api/v1/contacts/{id}/export.md?include_sensitive=true` returns private and secret details too (see the [API reference](api-reference.html)). An AI assistant connected over [MCP](mcp.html) can fetch the same document with the `export_contact_markdown` tool. There, asking for sensitive data adds private details only; secret details are never sent to an assistant.

For other formats, the same menu exports vCard 4.0, vCard 3.0 and JSContact. For a full backup, use the account bundle or CSV export (see [Settings](settings.html#account-bundle-export)).

## Delete and restore

A deleted contact goes to **Trash**, where you can **Restore** it. **Delete forever** (or emptying the trash) is permanent, and the Trash page states how long deleted items are kept on your server.
