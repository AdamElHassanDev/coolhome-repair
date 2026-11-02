# Only creates/edits/deletes OUR uniquely named manual test scene. Never executes it.
import copy,time
body=json.load(open('research/private/temporary-scene-draft.json'));fid=body['fid'];name=body['sceneInfo']['name']
if not name.startswith('CH-test-') or body.get('isCommon') is not False:raise RuntimeError('Invalid temporary-scene draft')
if any(k in body for k in ['conditions','triggerList','timer']):raise RuntimeError('Manual-only draft required')
meta=body['sceneInfo']['metaDataList']
if len(meta)!=1 or len(meta[0]['actionList'])!=1 or meta[0]['actionList'][0]['code']!='temp_set' or float(meta[0]['actionList'][0]['value'])!=19:raise RuntimeError('Safe no-op target-only draft required')
base=cfg['baseUrl']+'/v2/cep/enduserapi/'
before=s.get(base+'selectSceneList',params={'fid':fid,'page':1,'pageSize':50},timeout=15,allow_redirects=False).json();save('scene-crud-before',before)
if before.get('code')!=200:raise RuntimeError('Cannot back up current scenes')
created=s.post(base+'sceneCreate',json=body,timeout=15,allow_redirects=False).json();save('scene-crud-create',created);print('Temporary manual scene create code',created.get('code'),flush=True)
if created.get('code')!=200:raise RuntimeError('Create rejected; no retry')
sid=created.get('data')
if not isinstance(sid,(str,int)) or not str(sid):raise RuntimeError('Ambiguous new ID; inspect unique name before any cleanup')
sid=str(sid)
def detail():
 r=s.get(base+'selectSceneDetail',params={'fid':fid,'sceneId':sid},timeout=15,allow_redirects=False).json()
 if r.get('code')!=200:raise RuntimeError('Cannot verify new scene identity')
 data=r.get('data',{});info=data.get('sceneInfo',data)
 if not isinstance(info,dict) or info.get('name') not in [name,name+' E']:raise RuntimeError('Returned scene does not match our unique name; no deletion')
 return r
verified=detail();save('scene-crud-read',verified);print('Created scene identity verified',flush=True)
edit=copy.deepcopy(body);edit['sceneInfo']['sceneId']=sid;edit['sceneInfo']['name']=name+' E'
edited=s.post(base+'sceneEdit',json=edit,timeout=15,allow_redirects=False).json();save('scene-crud-edit',edited);print('Temporary scene edit code',edited.get('code'),flush=True)
verified=detail();save('scene-crud-read-after-edit',verified)
info=verified.get('data',{});info=info.get('sceneInfo',info);print('Edited name confirmed:',info.get('name')==name+' E',flush=True)
# Delete only the new ID after verifying its unique test-scene name. No execution endpoint exists here.
deleted=s.delete(base+'sceneDelete',params={'fid':fid,'sceneId':sid},timeout=15,allow_redirects=False).json();save('scene-crud-delete',deleted);print('Temporary scene cleanup code',deleted.get('code'),flush=True)
after=s.get(base+'selectSceneList',params={'fid':fid,'page':1,'pageSize':50},timeout=15,allow_redirects=False).json();save('scene-crud-after',after)
if after.get('code')!=200:raise RuntimeError('Cleanup not verifiable')
rows=after.get('data',{}).get('list',[])
if any(str(x.get('sceneId'))==sid or x.get('name') in [name,name+' E'] for x in rows):raise RuntimeError('Temporary scene still present; investigate cleanup')
print('Temporary scene removed and absence confirmed. No scene was executed.',flush=True)
