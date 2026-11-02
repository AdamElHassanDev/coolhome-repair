# Executed inside authorized probe-account process; never prints/saves account tokens.
import websocket,struct,time
uid=json.load(open('research/private/user-info.json'))['data']['uid']
d=devices[0];root='qd'+d['productKey']+d['deviceKey']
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
raw=ws.recv();print('MQTT CONNACK',raw.hex(),flush=True)
if raw!=b'\x20\x02\x00\x00':ws.close();raise RuntimeError('MQTT authentication not accepted')
topics=['q/2/d/'+root+'/'+suffix for suffix in ['ack_','bid_','loc_','onl_','ota_','bus_','inf_']]
ws.send_binary(packet(0x82,b'\x00\x01'+b''.join(st(t)+b'\x00' for t in topics)))
raw=ws.recv();print('MQTT SUBACK',raw.hex(),flush=True)
reqid=int(time.time()*1000)
codes=['switch','temp_set','room_temp','mode','fan_speed','temp_unit','display','fan_type','horizontal','eco','strong_wind_switch','silent_wind_switch','sleep']
msg={'type':'READ-ATTR','kv':json.dumps(codes,separators=(',',':')),'msgId':reqid,'productKey':d['productKey'],'deviceKey':d['deviceKey'],'isCache':False,'isCover':False,'cacheTime':0}
ws.send_binary(packet(0x30,st('q/1/d/'+root+'/bus_')+json.dumps(msg,separators=(',',':')).encode()))
events=[];until=time.monotonic()+30;ws.settimeout(5)
while time.monotonic()<until:
 try:
  raw=ws.recv()
  if not isinstance(raw,bytes):continue
  pos=0
  while pos<len(raw):
   h=raw[pos];pos+=1;n=0;m=1
   while True:
    v=raw[pos];pos+=1;n+=(v&127)*m;m*=128
    if v<128:break
   body=raw[pos:pos+n];pos+=n
   if h>>4==3:
    tl=int.from_bytes(body[:2],'big');topic=body[2:2+tl].decode();payload=body[2+tl:];qos=(h>>1)&3
    if qos:mid=payload[:2];payload=payload[2:];ws.send_binary(packet(0x40,mid))
    try:ev=json.loads(payload)
    except Exception:ev={'unparsedBytes':len(payload)}
    ev['_topic']=topic;ev['_retained']=bool(h&1);events.append(ev);save('mqtt-events',events);print('MQTT event',ev.get('type'),list(ev.keys()),flush=True)
 except websocket.WebSocketTimeoutException:continue
ws.close();print('Read-only event capture complete:',len(events),flush=True)
