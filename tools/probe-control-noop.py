# One authorized no-op control test: re-submit the currently reported Celsius target while AC is OFF.
# Never changes automations, power, mode, fan, temperature target or firmware.
import websocket,struct,time
uid=json.load(open('research/private/user-info.json'))['data']['uid'];d=devices[0];root='qd'+d['productKey']+d['deviceKey']
def st(x):
 b=x.encode();return struct.pack('!H',len(b))+b
def packet(h,b):
 n=len(b);r=bytearray()
 while True:
  v=n%128;n//=128;r.append(v|(128 if n else 0))
  if not n:break
 return bytes([h])+r+b
ws=websocket.create_connection('wss://iot-mqtt.elboni.net:8443/ws/v2',subprotocols=['mqtt'],timeout=12)
ws.send_binary(packet(0x10,st('MQTT')+bytes([4,0x42,0,40])+st('qu_'+str(uid)+'_'+str(int(time.time()*1000)))+st(s.headers['Authorization'])))
if ws.recv()!=b'\x20\x02\x00\x00':ws.close();raise RuntimeError('MQTT login not accepted')
topics=['q/2/d/'+root+'/'+x for x in ['ack_','onl_','bus_']];ws.send_binary(packet(0x82,b'\x00\x01'+b''.join(st(t)+b'\x00' for t in topics)));ws.recv()
def readframe(timeout=10):
 ws.settimeout(timeout);raw=ws.recv();res=[];pos=0
 while pos<len(raw):
  h=raw[pos];pos+=1;n=0;m=1
  while True:
   v=raw[pos];pos+=1;n+=(v&127)*m;m*=128
   if v<128:break
  body=raw[pos:pos+n];pos+=n
  if h>>4==3:
   tl=int.from_bytes(body[:2],'big');topic=body[2:2+tl].decode();payload=body[2+tl:];qos=(h>>1)&3
   if qos:mid=payload[:2];payload=payload[2:];ws.send_binary(packet(0x40,mid))
   e=json.loads(payload);e['_topic']=topic;e['_retained']=bool(h&1);res.append(e)
 return res
reqid=int(time.time()*1000);query={'type':'READ-ATTR','kv':json.dumps(['switch','temp_set','temp_unit','mode','eco']),'msgId':reqid,'productKey':d['productKey'],'deviceKey':d['deviceKey'],'isCache':False}
ws.send_binary(packet(0x30,st('q/1/d/'+root+'/bus_')+json.dumps(query).encode()))
before=None;events=[];until=time.monotonic()+15
while time.monotonic()<until:
 for e in readframe():
  events.append(e)
  if e.get('type')=='MATTR' and e.get('subtype')=='READRESP' and e.get('msgId')==reqid:before=e
 if before:break
if before is None:raise RuntimeError('No correlated fresh state: no command sent')
beforekv=before['data']['kv'];target=float(beforekv['temp_set'])
if beforekv['switch'] is not False or str(beforekv['temp_unit'])!='0' or not 16<=target<=31 or target*2!=round(target*2):raise RuntimeError('Safety precondition unmet: no command sent')
save('noop-control-before',before)
payload={'data':json.dumps([{'temp_set':target}],separators=(',',':')),'deviceList':[{'productKey':d['productKey'],'deviceKey':d['deviceKey'],'gatewayDeviceKey':'','gatewayProductKey':''}],'type':2,'isCache':2,'isCover':2,'dataFormat':2}
r=s.post(cfg['baseUrl']+'/v2/binding/enduserapi/batchControlDevice',json=payload,timeout=15,allow_redirects=False);ack=r.json();save('noop-control-server-ack',ack);print('No-op target submission: HTTP',r.status_code,'code',ack.get('code'),flush=True)
until=time.monotonic()+15
while time.monotonic()<until:
 try:
  for e in readframe(5):events.append(e)
 except websocket.WebSocketTimeoutException:continue
save('noop-control-events',events);reports=[e for e in events if e.get('type')=='MATTR' and e.get('subtype')=='REPORT' and e.get('createdAt',0)>before['createdAt']]
print('New genuine device reports:',len(reports),flush=True)
for e in reports:
 v=e.get('data',{}).get('kv',{});print('Report keys:',sorted(v),'target',v.get('temp_set'),flush=True)
ws.close()
