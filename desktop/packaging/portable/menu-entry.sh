#!/bin/sh
# Copyright (C) 2026 Christian Kierdorf
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Puts FindAPage into the menu of the system, with its icon, for this user only:
#   ./menu-entry.sh           after unpacking, and again when the folder was moved
#   ./menu-entry.sh --remove  takes it out again
# FindAPage runs without it, too.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
folder=${XDG_DATA_HOME:-$HOME/.local/share}/applications
entry=$folder/findapage-portable.desktop
if [ "${1:-}" = --remove ]; then
    rm -f "$entry"
    echo "Removed: $entry"
    exit 0
fi
case $here in
*[\"\`\$\\%]*) echo "The name of the folder has a character that a menu entry cannot have: $here" >&2; exit 1 ;;
esac
mkdir -p "$folder"
cat >"$entry" <<END
[Desktop Entry]
Type=Application
Name=FindAPage
Comment=Finds words in scanned PDFs
Comment[de]=Findet Wörter in gescannten PDFs
Exec="$here/bin/FindAPage"
Icon=$here/lib/FindAPage.png
Terminal=false
Categories=Office;
StartupWMClass=de.schliweb.findapage.desktop.App
END
echo "Made: $entry"
