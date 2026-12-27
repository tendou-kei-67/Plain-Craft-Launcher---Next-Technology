#!/bin/sh
set -eu
here=$(CDPATH='' cd "$(dirname "$0")" && pwd)
case "$(uname -m)" in
    x86_64) platform=ubuntu-debian-x64; [ ! -f /etc/arch-release ] || platform=arch-linux-x64 ;;
    aarch64|arm64) platform=linux-aarch64 ;;
    *) echo "Unsupported architecture" >&2; exit 1 ;;
esac
jar=${1:-"$here/PCL-NT-@VERSION@-$platform.jar"}
if [ ! -f "$jar" ] || [ ! -f "$here/PCL-NT.png" ]; then
    echo "Usage: sh install-linux.sh /path/to/PCL-NT.jar (keep PCL-NT.png next to this script)" >&2
    exit 1
fi
data=${XDG_DATA_HOME:-"$HOME/.local/share"}
app="$data/pcl-nt"
mkdir -p "$app" "$data/applications" "$data/icons/hicolor/48x48/apps"
install -m644 "$jar" "$app/PCL-NT.jar"
install -m644 "$here/PCL-NT.png" "$data/icons/hicolor/48x48/apps/io.pclnt.launcher.png"
# Escape both the Desktop Entry string and the quoted Exec argument.
path=$(printf '%s' "$app/PCL-NT.jar" | sed 's/\\/\\\\/g;s/["$`]/\\&/g;s/\\/\\\\/g;s/%/%%/g')
cat > "$data/applications/io.pclnt.launcher.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=PCL-NT
Exec=java -jar "$path"
Icon=io.pclnt.launcher
Terminal=false
Categories=Game;
EOF
echo "Installed PCL-NT for the current user."
