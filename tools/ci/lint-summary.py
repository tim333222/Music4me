"""Short summary of Android Lint results: counts per severity and the most important findings with location."""
import sys, xml.etree.ElementTree as ET
from collections import Counter
try:
    root = ET.parse(sys.argv[1]).getroot()
except Exception as e:
    print("no lint report:", e); sys.exit(0)
issues = root.findall("issue")
print("lint:", dict(Counter(i.get("severity") for i in issues)))
order = {"Fatal": 0, "Error": 1, "Warning": 2, "Information": 3}
for i in sorted(issues, key=lambda i: order.get(i.get("severity"), 9))[:80]:
    loc = i.find("location")
    where = (loc.get("file", "").split("/app/src/main/")[-1] + ":" + loc.get("line", "?")) if loc is not None else ""
    print(f'{i.get("severity")[:4]} {i.get("id")}: {i.get("message")[:160]}  @ {where}')
