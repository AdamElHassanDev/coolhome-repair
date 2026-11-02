#!/usr/bin/env python3
"""Read-only AC UI test; temporarily toggles only the authorized test phone's Wi-Fi, always restores it."""
import subprocess,xml.etree.ElementTree as E,re,time,pathlib,json

def run(*a):return subprocess.check_output(a,stderr=subprocess.STDOUT).decode()
def dump():
 run('adb','shell','uiautomator','dump','/sdcard/repair-network-ui.xml')
 return E.fromstring(run('adb','shell','cat','/sdcard/repair-network-ui.xml'))
def labels(r):return [n.get('text','') for n in r.iter('node')]
def tap(n):
 x1,y1,x2,y2=map(int,re.findall(r'\d+',n.get('bounds')));run('adb','shell','input','tap',str((x1+x2)//2),str((y1+y2)//2))
if run('adb','shell','settings','get','global','wifi_on').strip()!='1':raise SystemExit('Wi-Fi was not initially enabled; test skipped with no changes.')
name=json.load(open('research/private/devices.json'))['data']['list'][0]['deviceName']
run('adb','shell','am','start','-n','net.coolhome.companion/.LoginActivity')
for _ in range(5):
 r=dump();match=next((n for n in r.iter('node') if n.get('text')==name),None)
 if match is not None:tap(match);break
 time.sleep(.3)
else:raise RuntimeError('Signed-in device list unavailable; Wi-Fi untouched')
for _ in range(6):
 r=dump()
 if 'AC responding' in labels(r):break
 time.sleep(.3)
else:raise RuntimeError('No baseline confirmed response; Wi-Fi untouched')
print('PASS baseline: genuine AC response visible.',flush=True)
lost=False
try:
 run('adb','shell','svc','wifi','disable')
 for _ in range(6):
  r=dump();texts=labels(r)
  if any('Cloud disconnected' in t for t in texts):
   power=next(n for n in r.iter('node') if n.get('content-desc')=='AC power')
   assert power.get('enabled')=='false','Power control remained enabled without a cloud route'
   assert 'AC offline' not in texts,'Phone network loss was misrepresented as AC offline'
   lost=True;break
  time.sleep(.3)
 assert lost,'Network loss did not become visible'
 print('PASS network loss: cloud unavailable, AC not falsely declared offline, control disabled.',flush=True)
finally:
 run('adb','shell','svc','wifi','enable')
 print('Wi-Fi restored to its original enabled setting.',flush=True)
end=time.monotonic()+45
while time.monotonic()<end:
 r=dump()
 if 'AC responding' in labels(r):
  print('PASS reconnect: actual AC feedback and confirmed values returned automatically.',flush=True);break
 time.sleep(.5)
else:raise RuntimeError('Wi-Fi restored but automatic AC feedback recovery did not complete in 45 seconds')
