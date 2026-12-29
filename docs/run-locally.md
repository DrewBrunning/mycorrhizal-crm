---
title: Run it on your own computer
parent: Getting Started
nav_order: 2
---

# Run Mycorrhizal CRM on your own computer

You do not need a server to use Mycorrhizal CRM. You can run it on your own
Linux, macOS or Windows computer and open it in your web browser. You need to be
willing to install one other program, Docker. You also create an account and
sign in once, as you would on a server.

**How well this is tested.** The Linux steps on this page have been followed
from start to finish. **The macOS and Windows steps are untested: nobody has
tried them on a real computer yet.** Running through Docker Desktop on those two
is expected to work, but it is not tested in CI. See
[Supported versions](supported-versions.html).

## What this is, and when to use a server instead

The app runs on this computer and only this computer can open it. That means:

- A phone or another computer cannot reach it, so phone sync (CardDAV and
  CalDAV) and using the Android app with this data need a
  [server](self-hosting.html). The Android app also has
  [its own on-device mode](android-app.html), which keeps its data on the phone.
- Reminders are sent only while the computer is on and Docker is running. No
  email is set up, so no reminder emails are sent.
- **This computer may hold the only copy of your data.** Read
  [Back up and restore](#back-up-and-restore) before you put anything important
  in it.

## Install Docker

Docker is the program that runs Mycorrhizal CRM. Follow Docker's own guide for
your system:

- Linux: [install Docker Engine](https://docs.docker.com/engine/install/), then
  follow the [steps after installing](https://docs.docker.com/engine/install/linux-postinstall/)
  so you can use Docker without `sudo`.
- macOS: [install Docker Desktop on Mac](https://docs.docker.com/desktop/setup/install/mac-install/).
- Windows: [install Docker Desktop on Windows](https://docs.docker.com/desktop/setup/install/windows-install/).

Docker Desktop has its own
[licence terms](https://docs.docker.com/subscription/desktop-license/). Check
that they allow your use.

Start Docker before you go on. The commands below are typed into a terminal: the
program called Terminal on Linux and macOS, or PowerShell on Windows.

## Set up on Linux

1. Make a folder and go into it:

   ```sh
   mkdir ~/mycorrhizal
   cd ~/mycorrhizal
   ```

2. Download the two files into it. If your computer says `curl` is not found,
   install `curl` with your software manager first.

   ```sh
   curl -fL -o docker-compose.yml https://raw.githubusercontent.com/DrewBrunning/mycorrhizal-crm/main/local/docker-compose.yml
   curl -fL -o mycorrhizal-local.sh https://raw.githubusercontent.com/DrewBrunning/mycorrhizal-crm/main/local/mycorrhizal-local.sh
   ```

3. Run the launcher:

   ```sh
   sh mycorrhizal-local.sh
   ```

   The first time, it creates a file called `.env` and downloads the app, which
   takes a few minutes. Then it opens your browser. If no browser opens, type
   the address it shows (normally <http://localhost:7300>) into one.

4. Choose to register, and create your account. The first account is the
   administrator. Keep the password somewhere safe: it cannot be reset by email.

The `.env` file holds the secret key for your data. Files whose names start with
a dot are hidden; `ls -a` shows them. Never delete it.

## Set up on macOS

These steps are **untested**.

1. Make a folder and go into it:

   ```sh
   mkdir ~/mycorrhizal
   cd ~/mycorrhizal
   ```

2. Download the two files into it:

   ```sh
   curl -fL -o docker-compose.yml https://raw.githubusercontent.com/DrewBrunning/mycorrhizal-crm/main/local/docker-compose.yml
   curl -fL -o mycorrhizal-local.sh https://raw.githubusercontent.com/DrewBrunning/mycorrhizal-crm/main/local/mycorrhizal-local.sh
   ```

3. Start Docker Desktop, then run the launcher:

   ```sh
   sh mycorrhizal-local.sh
   ```

   The first time, it creates a file called `.env` and downloads the app, which
   takes a few minutes. Then it opens your browser.

4. Choose to register, and create your account. The first account is the
   administrator. Keep the password somewhere safe: it cannot be reset by email.

The `.env` file holds the secret key for your data. It is hidden in Finder.
Never delete it.

## Set up on Windows

These steps are **untested**.

1. Open PowerShell, make a folder and go into it:

   ```powershell
   mkdir $HOME\mycorrhizal
   cd $HOME\mycorrhizal
   ```

2. Download the two files into it (type `curl.exe`, not just `curl`):

   ```powershell
   curl.exe -fL -o docker-compose.yml https://raw.githubusercontent.com/DrewBrunning/mycorrhizal-crm/main/local/docker-compose.yml
   curl.exe -fL -o mycorrhizal-local.ps1 https://raw.githubusercontent.com/DrewBrunning/mycorrhizal-crm/main/local/mycorrhizal-local.ps1
   ```

3. Start Docker Desktop, then run the launcher:

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\mycorrhizal-local.ps1
   ```

   The first time, it creates a file called `.env` and downloads the app, which
   takes a few minutes. Then it opens your browser.

4. Choose to register, and create your account. The first account is the
   administrator. Keep the password somewhere safe: it cannot be reset by email.

The `.env` file holds the secret key for your data. Never delete it.

## Make it feel like an app

**Give it its own window and icon.** With the app open in your browser:

- Chrome or Edge: use the install button in the address bar, or look in the
  browser menu for the option to install the page as an app.
- Safari on macOS: choose **File → Add to Dock**.
- Firefox has no equivalent on most desktop systems. Use a bookmark.

That icon only opens the page. The app must already be running. It starts again
by itself whenever Docker starts, unless you stopped it yourself. If the page
does not load, start Docker and run the launcher.

**Start the launcher with a click:**

- Linux: create a file called `mycorrhizal.desktop` in
  `~/.local/share/applications/` with this text, replacing `YOUR-NAME` with your
  user name in both places. It then appears in your applications menu. If
  something goes wrong, the window stays open for a minute so you can read why.

  ```ini
  [Desktop Entry]
  Type=Application
  Name=Mycorrhizal CRM
  Exec=sh -c "sh /home/YOUR-NAME/mycorrhizal/mycorrhizal-local.sh || sleep 60"
  Path=/home/YOUR-NAME/mycorrhizal
  Terminal=true
  ```

- macOS (**untested**): make a copy that Finder can open, then double-click
  `mycorrhizal-local.command` in the folder.

  ```sh
  cd ~/mycorrhizal
  cp mycorrhizal-local.sh mycorrhizal-local.command
  chmod +x mycorrhizal-local.command
  ```

- Windows (**untested**): right-click the desktop, choose **New → Shortcut**,
  and enter this as the location, replacing `YOUR-NAME`. Close the window when
  it has finished.

  ```text
  powershell -NoExit -ExecutionPolicy Bypass -File "C:\Users\YOUR-NAME\mycorrhizal\mycorrhizal-local.ps1"
  ```

## Settings

You can add these lines to the `.env` file, then run the launcher again. Do not
change the `JWT_SECRET_KEY` line.

| Setting | What it does | Example |
|---|---|---|
| `LOCAL_PORT` | The number at the end of the address (default `7300`) | `LOCAL_PORT=7301` |
| `REMINDER_TIMEZONE` | Your time zone, for reminders. Without it, reminders use UTC. Use a name from the [list of time zones](https://en.wikipedia.org/wiki/List_of_tz_database_time_zones) | `REMINDER_TIMEZONE=Europe/Berlin` |
| `IMAGE_TAG` | Which version to run (default: the latest) | `IMAGE_TAG=1.9.0` |

To edit the file, use `nano .env` on Linux and macOS, or `notepad .env` on
Windows.

You stay signed in for up to a year. That is acceptable only because nothing but
your own computer can reach the app. **Do not use these files for a server**, and
do not change them to let other devices in. Anyone who can use your user account
on this computer can open your data.

## Stop and update

Type these in the `mycorrhizal` folder.

To stop the app:

```sh
docker compose stop
```

To update it, [back up](#back-up-and-restore) first, then:

```sh
docker compose stop
docker compose pull
```

and run the launcher.

## Back up and restore

A backup is the only way to get your data back if this computer breaks or is
lost. Keep a copy of the `backup` folder somewhere else, such as an external
drive. It contains everything, including the secret key, so keep it private.

The same commands work on all three systems. Type them in the `mycorrhizal`
folder. Use a new, empty `backup` folder each time: rename or move the previous
one first.

```sh
mkdir backup
docker compose stop
docker compose cp mycorrhizal:/app/data backup/data
docker compose cp mycorrhizal:/app/static backup/static
cp .env backup/.env
```

Then run the launcher again. Without `.env`, saved integration passwords cannot
be read.

To restore on a new computer: install Docker, make the `mycorrhizal` folder,
download the two files as in the setup steps, and copy your `backup` folder into
it. **Do not run the launcher yet.** Then:

```sh
cp backup/.env .env
docker compose create
docker compose cp backup/data/. mycorrhizal:/app/data
docker compose cp backup/static/. mycorrhizal:/app/static
```

Now run the launcher and sign in as before. Restore only onto a computer that
has no Mycorrhizal data yet.

## Move to a server later

[Set up the server](getting-started.html), then in the app on this computer
choose **Data → Export account bundle**, and on the server choose **Data →
Import account bundle**. [Account bundle export](settings.html#account-bundle-export)
explains what it carries. File attachments are **not** in the bundle, so
download those yourself. Keep your backup until you have checked the server.

## Remove it

In the `mycorrhizal` folder, this removes the app but **keeps your data**:

```sh
docker compose down
```

This **permanently deletes your data**. There is no undo:

```sh
docker compose down -v
```

## Problems

**"Docker is not running".** Start Docker Desktop, or on Linux run
`sudo systemctl start docker`. On Linux the same message appears if your user is
not allowed to use Docker: follow the
[steps after installing](https://docs.docker.com/engine/install/linux-postinstall/),
then sign out and in again.

**Port 7300 is already in use.** Another program is using that address. Add
`LOCAL_PORT=7301` to `.env` and run the launcher again.

**The `.env` file is lost.** The launcher will refuse to make a new one while
your data is still there, because a new key cannot read everything the old one
protected. Copy `.env` back from your backup.

**I forgot my password.** This setup has no email, so a password cannot be reset
by email. Some versions, including 1.9.x, still show a **Forgot password?** link
here. It sends nothing. Newer versions leave the link out when email is not set
up.
