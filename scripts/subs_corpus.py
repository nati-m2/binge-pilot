#!/usr/bin/env python3
"""Search results (no download, no quota) for every episode of a show, as a .tsv for SubCorpusTest.

Usage: scripts/subs_corpus.py <settings.properties> <show id> <out.tsv>
The settings file is the desktop app's (serverUri, serverToken). The token is never printed.
Then: SUBS_CORPUS=<out.tsv> gradlew -PplexOnly :core:test --tests "*SubCorpusTest*"  ->  <out>.report.txt
"""
import sys, json, urllib.request, urllib.parse, concurrent.futures as cf

conf = {}
for l in open(sys.argv[1], encoding='utf-8'):
    if '=' in l and not l.startswith('#'):
        k, v = l.rstrip('\n').split('=', 1); conf[k] = v.replace('\\:', ':')
BASE, TOK = conf['serverUri'], conf['serverToken']

def get(path, **q):
    q['X-Plex-Token'] = TOK
    u = BASE + path + ('&' if '?' in path else '?') + urllib.parse.urlencode(q)
    return json.load(urllib.request.urlopen(urllib.request.Request(u, headers={'Accept': 'application/json'}), timeout=60))['MediaContainer']

show, out = sys.argv[2], sys.argv[3]
title = get('/library/metadata/%s' % show)['Metadata'][0]['title']
eps = []
for s in get('/library/metadata/%s/children' % show)['Metadata']:
    for e in get('/library/metadata/%s/children' % s['ratingKey']).get('Metadata', []):
        f = next((p['file'] for m in e.get('Media', []) for p in m.get('Part', [])), '')
        eps.append(dict(id=e['ratingKey'], season=e.get('parentIndex'), episode=e.get('index'), file=f))

def search(e):
    e['res'] = []
    for lang in ('en', 'he'):
        try:
            r = get('/library/metadata/%s/subtitles' % e['id'], language=lang, hearingImpaired=0, forced=0)
            e['res'] += [(lang, s) for s in r.get('Stream', [])]
        except Exception as x:
            print('failed', e['id'], lang, type(x).__name__, file=sys.stderr)
    return e

with cf.ThreadPoolExecutor(4) as ex:
    eps = list(ex.map(search, eps))
clean = lambda t: (t or '').replace('\t', ' ').replace('\n', ' ')
with open(out, 'w', encoding='utf-8') as f:
    for e in eps:
        f.write('E\t%s\t%s\t%s\t%s\t%s\n' % (e['id'], clean(title), e['season'], e['episode'], clean(e['file'])))
        for lang, s in e['res']:
            f.write('R\t%s\t%d\t%d\t%d\t%s\n' % (lang, int(s.get('score') or 0), bool(s.get('perfectMatch')),
                                                  bool(s.get('hearingImpaired')), clean(s.get('title') or s.get('displayTitle'))))
print(len(eps), 'episodes,', sum(len(e['res']) for e in eps), 'results ->', out)
