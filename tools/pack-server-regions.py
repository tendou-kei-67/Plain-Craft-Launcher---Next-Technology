"""Create offline region indexes. Supply user-country-ipv4.csv and user-country-ipv6.csv from
https://github.com/sapics/ip-location-db/releases/tag/latest (user-country, PDDL 1.0).
Run from the project root with the input directory as the first argument. No server data is used.
"""
from pathlib import Path
from ipaddress import ip_address
import sys
import gzip
import csv

for version in (4, 6):
    rows = bytearray()
    last = -1
    country = None
    width = 4 if version == 4 else 16
    with (Path(sys.argv[1]) / f"user-country-ipv{version}.csv").open(encoding="ascii") as stream:
        for a, b, code in csv.reader(stream):
            lo, hi = int(ip_address(a)), int(ip_address(b))
            assert last < lo <= hi and len(code) == 2 and code.isalpha()
            if last + 1 < lo:
                rows += (last+1).to_bytes(width, 'big') + b'--'
                country = None
            if code != country:
                rows += lo.to_bytes(width, 'big') + code.encode('ascii')
            last, country = hi, code
    if last+1 < 1 << (width*8):
        rows += (last+1).to_bytes(width,'big') + b'--'
    assert len(rows) > 100000
    target = Path(f"src/main/resources/io/pclnt/server/country-v{version}.gz")
    target.write_bytes(gzip.compress(rows,mtime=0))
    print(target, target.stat().st_size)
