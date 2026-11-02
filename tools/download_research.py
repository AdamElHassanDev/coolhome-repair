import requests,concurrent.futures,pathlib
from bs4 import BeautifulSoup
root=pathlib.Path('research/apks')
def get(v):
 u='https://apkpure.net/philips-coolhome/com.philipsch.androidpr/download/'+v
 r=requests.get(u,timeout=40); pathlib.Path('research/'+v+'.html').write_text(r.text)
 s=BeautifulSoup(r.text,'html.parser'); links=[a['href'] for a in s.find_all('a',href=True) if 'd.apkpure.net/b/' in a['href']]
 if not links: return (v,'no download')
 r=requests.get(links[0],timeout=120); p=root/(v+'.xapk'); p.write_bytes(r.content); return (v,r.status_code,len(r.content))
with concurrent.futures.ThreadPoolExecutor(max_workers=3) as e:
 for x in e.map(get,['V1.2.5','V1.2.4','V1.2.0']): print(x,flush=True)
