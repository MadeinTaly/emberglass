"""The Italian texts must match the English ones: same resources, same placeholders, no stale key in the web page."""
import re
import xml.etree.ElementTree as ET


def strings(path):
    out = {}
    for n in ET.parse(path).getroot():
        items = [i.text or "" for i in n] or [n.text or ""]
        out[n.get("name")] = [sorted(re.findall(r"%\d\$[.\d]*[a-z]", t)) for t in items]
    return out


en, it = strings("app/res/values/strings.xml"), strings("app/res/values-it/strings.xml")
assert en.keys() == it.keys(), en.keys() ^ it.keys()
for k in en:
    assert en[k] == it[k], k

page = open("app/assets/index.html", encoding="utf-8").read()
table = re.search(r"const IT = \{\n(.*?)\n\};", page, re.S)
rest = page.replace(table.group(0), "")
for key, text in re.findall(r'^  "(.*?)": "(.*?)",$', table.group(1), re.M):
    assert key in rest or key in open("app/src/app/emberglass/Pro.java", encoding="utf-8").read(), "unused: " + key
    assert re.findall(r"\{\d\}", key) == re.findall(r"\{\d\}", text), key
print("translations ok")
