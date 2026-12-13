#!/usr/bin/env python3
"""Search results (no download, no quota) for every episode of a show, as a .tsv for SubCorpusTest.

Usage: scripts/subs_corpus.py <settings.properties> <show id> <out.tsv>
The settings file is the desktop app's (serverUri, serverToken). The token is never printed.
With bp.osApiKey in ~/.gradle/gradle.properties (or OS_API_KEY), each result is also marked listed or not
under the episode's IMDb id at OpenSubtitles (search only), as the app does.
Then: SUBS_CORPUS=<out.tsv> gradlew -PplexOnly :core:test --tests "*SubCorpusTest*"  ->  <out>.report.txt
"""
import sys, os, re, json, time, threading, urllib.request, urllib.parse, concurrent.futures as cf

conf = {}
for l in open(sys.argv[1], encoding='utf-8'):
    if '=' in l and not l.startswith('#'):
        k, v = l.rstrip('\n').split('=', 1); conf[k] = v.replace('\\:', ':')
BASE, TOK = conf['serverUri'], conf['serverToken']

def get(path, **q):
    q['X-Plex-Token'] = TOK
    u = BASE + path + ('&' if '?' in path else '?') + urllib.parse.urlencode(q)
    return json.load(urllib.request.urlopen(urllib.request.Request(u, headers={'Accept': 'application/json'}), timeout=60))['MediaContainer']

OS_KEY = os.environ.get('OS_API_KEY') or next((l.split('=', 1)[1].strip() for l in open(os.path.expanduser('~/.gradle/gradle.properties'))
                                              if l.startswith('bp.osApiKey=')), '')
_lock = threading.Lock()

def listed(imdb, lang):
    """OpenSubtitles file ids under an IMDb id, or None (no key, no id, no answer). 5 requests a second at most."""
    if not OS_KEY or not imdb: return None
    with _lock:
        time.sleep(0.25)
        u = 'https://api.opensubtitles.com/api/v1/subtitles?' + urllib.parse.urlencode({'imdb_id': imdb.lstrip('t').lstrip('0'), 'languages': lang})
        try:
            r = urllib.request.Request(u, headers={'Api-Key': OS_KEY, 'User-Agent': 'BingePilot corpus', 'Accept': 'application/json'})
            body = urllib.request.urlopen(r, timeout=30).read().decode()
        except Exception as x:
            print('index failed', imdb, lang, type(x).__name__, file=sys.stderr); return None
    return set(re.findall(r'"file_id"\s*:\s*(\d+)', body))

show, out = sys.argv[2], sys.argv[3]
title = get('/library/metadata/%s' % show)['Metadata'][0]['title']
eps = []
for s in get('/library/metadata/%s/children' % show)['Metadata']:
    for e in get('/library/metadata/%s/children' % s['ratingKey']).get('Metadata', []):
        f = next((p['file'] for m in e.get('Media', []) for p in m.get('Part', [])), '')
        imdb = next((g['id'][7:] for g in get('/library/metadata/%s' % e['ratingKey'])['Metadata'][0].get('Guid', []) if g['id'].startswith('imdb://')), '')
        eps.append(dict(id=e['ratingKey'], season=e.get('parentIndex'), episode=e.get('index'), file=f, imdb=imdb))

def search(e):
    e['res'] = []
    for lang in ('en', 'he'):
        try:
            r = get('/library/metadata/%s/subtitles' % e['id'], language=lang, hearingImpaired=0, forced=0)
            ids = listed(e['imdb'], lang)
            e['res'] += [(lang, s, None if ids is None else s.get('sourceKey', '').rsplit('/', 1)[-1] in ids) for s in r.get('Stream', [])]
        except Exception as x:
            print('failed', e['id'], lang, type(x).__name__, file=sys.stderr)
    return e

with cf.ThreadPoolExecutor(4) as ex:
    eps = list(ex.map(search, eps))
clean = lambda t: (t or '').replace('\t', ' ').replace('\n', ' ')
with open(out, 'w', encoding='utf-8') as f:
    for e in eps:
        f.write('E\t%s\t%s\t%s\t%s\t%s\n' % (e['id'], clean(title), e['season'], e['episode'], clean(e['file'])))
        for lang, s, ok in e['res']:
            f.write('R\t%s\t%d\t%d\t%d\t%s\t%s\n' % (lang, int(s.get('score') or 0), bool(s.get('perfectMatch')),
                                                  bool(s.get('hearingImpaired')), clean(s.get('title') or s.get('displayTitle')),
                                                  '' if ok is None else int(ok)))
print(len(eps), 'episodes,', sum(len(e['res']) for e in eps), 'results ->', out)
