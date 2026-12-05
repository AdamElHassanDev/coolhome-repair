#!/usr/bin/env python3
"""Authorized account research session. Password/token stay in process memory; default commands only read."""
import sys
sys.path.insert(0,"research/python")
import getpass,hashlib,base64,secrets,string,subprocess,json,pathlib,os,requests
cfg={}
for line in pathlib.Path('app/src/main/assets/quec-auth.properties').read_text().splitlines():
 if '=' in line and not line.startswith('#'):
  k,v=line.split('=',1);cfg[k]=v
email=input('Email: ').strip();password=getpass.getpass('Password: ')
nonce=''.join(secrets.choice(string.ascii_letters+string.digits) for _ in range(16))
key=hashlib.md5(nonce.encode()).hexdigest().upper()[8:24];iv=key[8:]+key[:8]
cipher=subprocess.run(['openssl','enc','-aes-128-cbc','-K',key.encode().hex(),'-iv',iv.encode().hex()],input=password.encode(),capture_output=True,check=True).stdout
password=None
enc=base64.encodebytes(cipher).decode();sig=hashlib.sha256((email+enc+nonce+cfg['userDomainSecret']).encode()).hexdigest()
s=requests.Session();s.headers.update({'X-Q-Language':'EN'})
r=s.post(cfg['baseUrl']+'/v2/enduser/enduserapi/emailPwdLogin',data={'email':email,'pwd':enc,'random':nonce,'userDomain':cfg['userDomain'],'signature':sig},timeout=20,allow_redirects=False)
j=r.json();print('Authentication code:',j.get('code'),flush=True)
if j.get('code')!=200:raise SystemExit('No retry performed.')
s.headers['Authorization']=j['data']['accessToken']['token']
rt=(j['data'].get('refreshToken') or {}).get('token','')
import time as _t
print('Expiry (expirationTime): access',(j['data'].get('accessToken') or {}).get('expirationTime'),'refresh',(j['data'].get('refreshToken') or {}).get('expirationTime'),'now',int(_t.time()),'has refresh token:',bool(rt),flush=True)
j=None;enc=None;sig=None
out=pathlib.Path('research/private');out.mkdir(mode=0o700,parents=True,exist_ok=True);os.chmod(out,0o700)
def save(name,v):
 p=out/(name+'.json');fd=os.open(p,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
 with os.fdopen(fd,'w') as f:json.dump(v,f,ensure_ascii=False,indent=2)
def read(path,q,name):
 rr=s.get(cfg['baseUrl']+path,params=q,timeout=20,allow_redirects=False);v=rr.json();save(name,v);print(name,'HTTP',rr.status_code,'code',v.get('code'),flush=True);return v
print('Ready: devices, tsl INDEX, attrs INDEX, info INDEX, timers INDEX, curves INDEX, backup, refresh, read PATH JSONQUERY NAME, quit',flush=True)
devices=[]
while True:
 try:
  cmd=input('probe> ').strip();a=cmd.split(' ',3)
  if cmd=='quit':break
  if cmd=='refresh':
   # Same request as the app (official V1.2.5 IHttpNetServiceImpl.refreshToken). Prints no tokens.
   rr=requests.put(cfg['baseUrl']+'/v2/enduser/enduserapi/refreshToken',data={'refreshToken':rt},timeout=20,allow_redirects=False)
   v=rr.json();d=v.get('data') or {};na=(d.get('accessToken') or {});nr=(d.get('refreshToken') or {})
   print('Refresh HTTP',rr.status_code,'code',v.get('code'),'access exp',na.get('expirationTime'),'refresh exp',nr.get('expirationTime'),'now',int(_t.time()),
         'access changed:',bool(na.get('token')) and na.get('token')!=s.headers['Authorization'],'refresh changed:',bool(nr.get('token')) and nr.get('token')!=rt,flush=True)
   if v.get('code')==200 and na.get('token'):
    s.headers['Authorization']=na['token'];rt=nr.get('token') or rt
    u=s.get(cfg['baseUrl']+'/v2/enduser/enduserapi/userInfo',timeout=20).json();print('New token works (userInfo code):',u.get('code'),flush=True)
   v=None;d=None;na=None;nr=None
   continue
  if cmd=='devices':
   v=read('/v2/binding/enduserapi/userDeviceList',{'page':1,'pageSize':50,'isAssociation':'false'},'devices')
   d=v.get('data');devices=d if isinstance(d,list) else d.get('list',[]) if isinstance(d,dict) else []
   print('Device count:',len(devices),flush=True)
   for i,d in enumerate(devices):print(i,d.get('deviceName'),d.get('productName'),flush=True)
  elif a[0] in ['tsl','attrs','info']:
   i=int(a[1]);d=devices[i];pk=d['productKey'];dk=d['deviceKey'];action=a[0];path={'tsl':'productTSL','attrs':'getDeviceBusinessAttributes','info':'deviceInfo'}[action];q={'pk':pk}
   if action!='tsl':q['dk']=dk
   read('/v2/binding/enduserapi/'+path,q,action+'-'+str(i))
  elif a[0] in ['timers','curves']:
   # Read-only: the same list calls the app's Timers and Sleep curves screens make.
   i=int(a[1]);d=devices[i];pk=d['productKey'];dk=d['deviceKey']
   if a[0]=='timers':v=read('/v2/cep/enduserapi/v2/getCronJobList',{'pk':pk,'dk':dk,'groupId':'eblds','pageSize':100},'timers-'+str(i))
   else:v=read('/v2/cep/enduserapi/app-sleep-curve/list',{'deviceKey':dk,'productKey':pk},'curves-'+str(i))
   data=v.get('data');rows=data if isinstance(data,list) else (data or {}).get('list',[]) if isinstance(data,dict) else []
   print(a[0],'count:',len(rows),'shape:',type(data).__name__,'first keys:',sorted(rows[0].keys()) if rows and isinstance(rows[0],dict) else [],flush=True)
  elif a[0]=='plugin':
   plugin=pathlib.Path(a[1]).resolve();base=pathlib.Path('tools').resolve()
   if base not in plugin.parents:raise ValueError('Trusted local tools only')
   exec(compile(plugin.read_text(),str(plugin),'exec'),globals(),locals())
  elif a[0]=='watch':
   import websocket,time
   i=int(a[1]);d=devices[i];ws=websocket.create_connection('wss://iot-mqtt.elboni.net/ws/v1',timeout=15)
   ws.send(json.dumps({'cmd':'login','data':{'token':s.headers['Authorization']}}));first=json.loads(ws.recv());print('WS login:',first.get('data',{}).get('code'),flush=True)
   ws.send(json.dumps({'cmd':'subscribe','data':[{'productKey':d['productKey'],'deviceKey':d['deviceKey'],'messageType':['ONLINE','STATUS','MATTR-REPORT','MATTR-READRESP','MEVENT-INFO','MEVENT-WARN','MEVENT-ERROR','MSERV-OUTPUT']}]}));events=[];until=time.monotonic()+45
   while time.monotonic()<until:
    try:
     ev=json.loads(ws.recv());events.append(ev);print('Event',ev.get('cmd'),list(ev.keys()),flush=True);save('ws-events',events)
    except websocket.WebSocketTimeoutException:break
   ws.close()
  elif cmd=='backup':
   for kind,path in [('automation','automation/list'),('scenes','selectSceneList')]:
    for page in range(1,101):
     v=read('/v2/cep/enduserapi/'+path,{'page':page,'pageSize':50},kind+'-page-'+str(page));data=v.get('data');rows=data if isinstance(data,list) else data.get('list',[]) if isinstance(data,dict) else []
     if v.get('code')!=200 or len(rows)<50:break
  elif a[0]=='read' and len(a)==4:
   path,q,name=a[1],json.loads(a[2]),a[3]
   if not path.startswith('/v2/') or any(x in path.lower() for x in ['delete','save','edit','status','control','execute','test','del/']):raise ValueError('Read-only route required')
   read(path,q,name)
  else:print('Unknown command',flush=True)
 except Exception as e:print('Command failed:',type(e).__name__,flush=True)
s.close()
