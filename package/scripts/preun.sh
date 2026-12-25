#!/system/bin/sh
# Home Background preuninstall.
#
# NEMESIS runs this hook on an UPDATE as well as an uninstall. On an update the
# pictures chosen in Background Changer must survive, or the next rebuild falls
# back to the picture the package was built with and the home screen changes by
# itself. An update is told apart by the new version waiting in the stage folder
# (NEMESIS 1.17.4 and later: /data/nemesis/stage; before that: /data/local/tmp/nemesis/stage,
# which 1.17.4 keeps as a link, so both paths are checked).
ID=home.background
for s in /data/nemesis/stage /data/local/tmp/nemesis/stage; do
    if [ -d "$s/$ID" ]; then
        echo "update: keeping the pictures in /data/nemesis/home-background"
        exit 0
    fi
done

# A real uninstall: the home screen goes back to stock, so the saved pictures and
# the backup of the firmware's own backgrounds are no longer needed.
echo "uninstall: removing the saved pictures"
rm -rf /data/nemesis/home-background

# The ccNC theme lives in ccNC Home's own data, not under /data/nemesis, so removing the
# folder above would leave it behind and ccNC would keep showing it with no app to change
# it. ccNC falls back to its default theme once the folder is gone.
CCNC=/data/data/dev.ccnc.home/files/themes/my-background
if [ -d "$CCNC" ]; then
    echo "uninstall: removing the ccNC theme"
    rm -rf "$CCNC"
    am broadcast -f 32 -n dev.ccnc.home/.ThemeInstalledReceiver --es pack my-background >/dev/null 2>&1
fi
exit 0
