"""Writes precache.json (every file of the production build) next to index.html, for sw.js.
Usage: python3 tools/precache.py <dist dir>"""
import json, os, sys

dist = sys.argv[1]
files = sorted(os.path.relpath(os.path.join(d, f), dist).replace(os.sep, '/')
               for d, _, fs in os.walk(dist) for f in fs
               if f not in ('precache.json', 'sw.js') and not f.endswith(('.map', '.LICENSE.txt')))
json.dump(files, open(os.path.join(dist, 'precache.json'), 'w'), indent=0)
print(len(files), 'files')
