"""Build an AltStore Classic / SideStore source for the IPA being released."""
import datetime
import json
import pathlib
import plistlib
import sys
import zipfile

out = pathlib.Path(sys.argv[1])
ipa, = out.glob("*.ipa")
with zipfile.ZipFile(ipa) as archive:
    app = "Payload/VOTube.app/"
    info = plistlib.loads(archive.read(app + "Info.plist"))
    for name in ("VOTube", "vot_ios_bridge.js", "vot-min.user.js", "votube_extensions.js",
                 "THIRD_PARTY_VOT_LICENSE.txt", "Assets.car"):
        assert archive.getinfo(app + name).file_size > 0, name
version = info["CFBundleShortVersionString"]
assert ipa.name == f"VOTube-v{version}.ipa"
repo = "Kanoel7/votube-android"
base = f"https://github.com/{repo}/releases"
icon = f"https://raw.githubusercontent.com/{repo}/main/ios/VOTube/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png"
release = dict(version=version, date=datetime.date.today().isoformat(),
               downloadURL=f"{base}/download/v{version}/{ipa.name}",
               size=ipa.stat().st_size, minOSVersion=info["MinimumOSVersion"])
app = dict(name="VOTube", bundleIdentifier=info["CFBundleIdentifier"], developerName="Kanoel7",
           localizedDescription="Закадровый перевод VOT и метки SponsorBlock для YouTube.",
           iconURL=icon, tintColor="FF443A", versions=[release],
           appPermissions=dict(entitlements=[], privacy={}))
source = dict(name="VOTube", identifier="com.votube.source", iconURL=icon, apps=[app], news=[],
              sourceURL=f"{base}/latest/download/source.json")
(out / "source.json").write_text(json.dumps(source, indent=2, ensure_ascii=False) + "\n")
