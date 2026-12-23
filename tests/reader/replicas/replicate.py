"""Run from repository root on three fresh, disposable Android emulators only.
Build with gradle -I tests/reader/replicas/runner.gradle :app:assembleDebug :app:assembleDebugAndroidTest.
Install both APKs on the three emulators before starting. Never use personal data.
"""
import base64
import hashlib
import json
import socket
import subprocess
import sys
import urllib.parse
from contextlib import ExitStack

daily='--daily' in sys.argv
provider, *serials = [x for x in sys.argv[1:] if x not in ('--catalog','--daily')]
if provider!='google' or len(set(serials)) != 3 or len(serials)!=3:
    raise SystemExit("use google and three emulator serials")
disk = {}
writes = []
methods=[]
from collections import Counter
ledger = Counter()
totals = Counter()
def charge(verb,key,query):
    if verb == 'GET':
        if key=='about': return 'account',5
        if key=='files': return 'list',100
        return ('download',200) if 'alt=media' in query else ('metadata',5)
    assert verb in ('POST','PATCH','DELETE')
    return verb,50
def report(label):
    print("QUOTA",label,dict(ledger),flush=True)
    ledger.clear()

lost = False
hidden = set()
def response(data=b'',code=200):
    if not isinstance(data,bytes):
        data=json.dumps(data).encode()
    return dict(status=code,data=base64.b64encode(data).decode())
def meta(key):
    name,data=disk[key]
    return dict(name=name,id=key,sha256Checksum=hashlib.sha256(data).hexdigest(),trashed=False)
def serve(req):
    global lost
    u=urllib.parse.urlparse(req['url'])
    verb=req['method']
    key=u.path.split('/')[-1]
    methods.append((verb,key,u.query))
    label,units=charge(verb,key,u.query)
    for book in (ledger,totals):
        book[label]+=1
        book['units']+=units
        book['requests']+=1
    data=base64.b64decode(req['data'])
    if verb=='GET':
        if key=='about':return response(dict(user=dict(permissionId='test')))
        if key=='files':return response(dict(files=[meta(k) for k in disk if k not in hidden]))
        if key not in disk:return response(b'',404)
        return response(meta(key) if 'fields=' in u.query else disk[key][1])
    if verb=='DELETE':
        writes.append('DELETE '+key)
        del disk[key]
        return response(b'',204)
    if verb=='POST':
        name=json.loads(base64.b64decode(req['meta']))['name']
        key='file'+str(max((int(k[4:]) for k in disk),default=0)+1)
    elif verb=='PATCH':name=disk[key][0]
    else:raise ValueError(req['url'])
    disk[key]=(name,data)
    writes.append(name[:24])
    if lost and name.startswith('tapex-v1-'):
        lost=False
        return dict(lost=True)
    assert 'sha256Checksum' in u.query
    return response(meta(key),200)

def send(stream,obj):
    stream.write(json.dumps(obj).encode()+b'\n')
    stream.flush()
clients={}
last={}
def step(who,**op):
    stream=clients[who]
    writes.clear()
    offset=len(methods)
    send(stream,op)
    while True:
        row=json.loads(stream.readline())
        if 'method' not in row:break
        send(stream,serve(row))
    if 'error' in row:
        if 'lost reply' in row['error']:
            print(who,'server accepted upload, reply lost',flush=True)
            return
        raise RuntimeError(row['error'])
    if 'units' in row:
        assert row['units']==sum(charge(*m)[1] for m in methods[offset:]),row
        assert row['requests']==len(methods)-offset,row
    last[who]=row
    s=row.get('state',{})
    pos=s.get('pos',{}).get('progress')
    notes=','.join(n['quote'] for n in s.get('notes',[]))
    print(who,','.join(op),pos,s.get('minutes'),notes,row.get('word'),row.get('shelf'),
          'remote',row.get('available'),'conflict',row.get('conflicts',[]),'writes',writes,flush=True)
    return row
def cycle(order='ABC',quiet=False):
    for who in order:
        row=step(who,sync=True)
        assert not row['conflicts'], (who,row)
        if quiet:assert not writes,(who,writes)
def check(pos,minutes,notes,meaning,shelf=True):
    assert len({last[x]['hash'] for x in 'ABC'})==1
    for who in 'ABC':
        row=last[who]
        state=row['state']
        actual=(state['pos']['progress'],state['minutes'],sorted(n['quote'] for n in state['notes']),row['word'],row['shelf'])
        assert actual==(pos,minutes,sorted(notes),meaning,shelf),(who,actual)
    assert sum(name.startswith('tapex-file-') for name,data in disk.values())==1

def scenario():
    global lost
    print('1. new book, empty client, local rename, no write after convergence')
    step('A',connect=True,create=False,minutes=10,pos=10,layout='pages',note='one',card='fruit',shelf=True,sync=True)
    assert step('B',connect=True,sync=True)['available']==1
    step('B',download=True)
    step('C',connect=True,create=False,sync=True)
    cycle()
    report('initial')
    cycle('CBA',True)
    report('idle-ABC')
    check(10,10,['one'],'fruit')
    print('2. independent offline edits, crash between JS and Android, retry')
    step('A',minutes=2,note='two')
    step('B',minutes=5,pos=55,sync=True)
    step('C',minutes=3,card='orange',sync=True,breakAfterJS=True)
    cycle('CABABC')
    cycle(quiet=True)
    check(55,20,['one','two'],'orange')
    assert last['A']['state']['pos']['layout']=='pages'
    assert last['C']['state']['pos'].get('layout')!='pages'
    print('3. stale disconnected client, delete vs edit, one word and two independent positions')
    step('C',disconnect=True)
    step('A',remove='one',pos=35,card='citrus',minutes=1,sync=True)
    step('B',edit='one',pos=75,card='colour',minutes=4,note='three')
    disputed=step('B',sync=True)['conflicts']
    assert sorted(disputed)==['note','position','words'],disputed
    step('A',pos=40,sync=True)
    assert 'position' in step('B',sync=True,resolve=True)['conflicts']
    assert step('B',sync=True,resolve=True)['conflicts']==[]
    step('C',minutes=2,connect=True,sync=True)
    cycle('ABCCBA')
    cycle(quiet=True)
    check(75,27,['edited','two','three'],'colour')
    print('4. lost upload reply, deletion, old path, shelf removal')
    lost=True
    step('A',pos=22,minutes=1,remove='two',shelf=False,sync=True)
    assert not lost
    cycle('CBAABC')
    step('C',create=True,sync=True)
    cycle('ABC',True)
    check(22,28,['edited','three'],'colour',False)
    print('5. stats disabled while B reads, then enabled')
    step('B',stats=False,minutes=7,note='four',sync=True)
    step('A',minutes=3,sync=True)
    step('C',sync=True)
    assert last['C']['state']['minutes']==31
    step('B',stats=True,sync=True)
    cycle('CABABC')
    cycle(quiet=True)
    check(22,38,['edited','three','four'],'colour',False)
    print('6. all three publish from the same snapshot with independent positions')
    # Delay visibility of other replicas until each device has published its own changes.
    snapshot=disk.copy()
    updates={}
    for who,p,m in [('A',30,1),('B',65,2),('C',95,3)]:
        disk.clear()
        disk.update(snapshot)
        row=step(who,pos=p,minutes=m,note=who,sync=True)
        assert not row['conflicts']
        diff={k:v for k,v in disk.items() if snapshot.get(k)!=v}
        assert not updates.keys() & diff.keys()
        updates.update(diff)
    disk.update(updates)
    for who,p in [('C',95),('B',65),('A',30)]:
        row=step(who,sync=True)
        assert row['conflicts']==['position']
        assert sorted(o['progress'] for o in row['options'])==[30,65,95]
        assert len(row['origins'])==3 and all(v['label'] and v['time']>0 for v in row['origins'])
        assert row['state']['pos']['progress']==p
        assert row['state']['minutes']==44
        assert len(row['state']['notes'])==6
    assert not step('B',resolve=True,sync=True)['conflicts']
    cycle('CABABC')
    cycle('BCA',True)
    check(65,44,['edited','three','four','A','B','C'],'colour',False)
    print('7. same place on two clients, then deliberate rewind; no resurrection from stale C')
    step('A',pos=80,remove='A')
    step('B',pos=80)
    cycle('BA')
    step('B',pos=12,sync=True)
    cycle('CABC')
    cycle('ABC',True)
    check(12,44,['edited','three','four','B','C'],'colour',False)
    print('8. identical book created three times before other uploads become visible')
    name='tapex-file-'+hashlib.sha256(b'The same book on three devices').hexdigest()
    for who in 'ABC':
        step(who,race=True,sync=True)
        hidden.update(k for k,(n,_) in disk.items() if n==name)
    assert len(hidden)==3
    hidden.clear()
    cycle()
    cycle(quiet=True)
    assert sum(n==name for n,_ in disk.values())==1
    print('9. selected file replaced at the same path, then send only reading records')
    before=step('A',select=True,sync=True)['hash']
    row=step('A',replace=True,pos=7,note='private',sync=True)
    after=row['hash']
    assert after!=before and row['available']==1
    assert row['state']['minutes']==0 and len(row['state']['notes'])==1
    assert all(n!='tapex-file-'+after for n,_ in disk.values())
    cycle('BCA')
    cycle(quiet=True)
    for who in 'BC':
        assert last[who]['state']['pos']['progress']==12 and last[who]['available']==0
        own=next(data for n,data in disk.values() if n=='tapex-v1-'+who.lower()*32+'.json')
        assert json.loads(own)['books'][after]['n:private']['value']['quote']=='private'
    print('10. exclude a book even with all files and sections enabled')
    private=step('A',exclude=True,pos=8,minutes=17,note='super-secret',shelf=True,sync=True)
    assert private['shelf'] and private['state']['minutes']==17
    cycle('CBA')
    cycle(quiet=True)
    def no_leaks():
        for name,data in disk.values():
            assert private['hash'] not in name
            for forbidden in [private['hash'].encode(), b'super-secret', b'Never share', b'Secret example', b'en|secret']:
                assert forbidden not in data,(name,forbidden)
    no_leaks()
    print('11. fifty local saves followed by fifty full transfers with progress and time changes')
    report('stress')
    methods.clear()
    for i in range(50):step('B',pos=i+1)
    assert not methods
    report('50-local')
    for i in range(50):step('B',pos=i+2,minutes=1,sync=True)
    report('50-progress-stats')
    edits=sum(v in ('POST','PATCH','PUT') for v,k,q in methods)
    assert edits==100,edits
    units=sum(charge(v,k,q)[1] for v,k,q in methods)
    print('REQUESTS',len(methods),'writes',edits,'Google quota units',units)
    cycle('CABABC')
    cycle(quiet=True)
    report('catch-up')
    print('QUOTA all',dict(totals))
    assert last['B']['state']['minutes']==last['C']['state']['minutes']==94
    assert last['A']['state']['minutes']==17
    no_leaks()
    print('12. Android memory cache discarded, unchanged Drive snapshots')
    for who in 'ABC':
        row=step(who,cold=True,sync=True)
        assert row['units']==105 and row['requests']==2 and not writes,row
    report('cold-ABC')
    print('13. Automatic light sync, 50 local position saves and a single exchange')
    for i in range(50):step('B',pos=i+3)
    assert not ledger
    row=step('B',sync=True,auto=True)
    assert row['units']==155 and row['requests']==3 and len(writes)==1,row
    assert "tapex-file-" not in urllib.parse.unquote_plus(methods[-2][2])
    assert "tapex-stats-v1-" in urllib.parse.unquote_plus(methods[-2][2])
    report('batch-50')
    cycle("CABC")
    assert last['B']['state']['pos']['progress']==last['C']['state']['pos']['progress']==52
    no_leaks()
    report('batch-catch-up')
    print('PASS',provider,serials)

def catalog():
    def blobs():
        return {name[11:] for name,data in disk.values() if name.startswith('tapex-file-')}
    print('1. list only, no binary or hidden PDF')
    a=step('A',connect=True,list=False,sample=True,pos=22,sync=True,inspect=True)
    old=a['hash']
    assert a['total']==1 and not blobs()
    b=step('B',connect=True,list=False,sync=True,inspect=True)
    assert b['available']==1 and b['downloadable']==0 and b['remoteProgress']==22,b
    assert all(b'hidden.pdf' not in data for name,data in disk.values())
    print('2. manual copy, rename, single upload, retry')
    step('C',connect=True,list=False,sample=True,sync=True)
    c=step('C',rename=True,sync=True,inspect=True)
    assert c['hash']==old and c['available']==0 and c['state']['pos']['progress']==22
    a=step('A',list=True,sync=True,inspect=True)
    assert blobs()=={old} and a['existing']==1
    assert step('B',sync=True)['downloadable']==1
    step('B',download=True)
    cycle()
    cycle(quiet=True)
    assert blobs()=={old}
    print('3. remove local, fetch again, delete Drive file while C offline')
    b=step('B',localDelete=True,sync=True,inspect=True)
    assert not b['exists'] and b['downloadable']==1 and blobs()=={old}
    # B only has a cloud copy. Removing the Drive file must not offer a phantom
    # list-only book on B, nor delete A and C's real files.
    b=step('B',action='drive',target=old,sync=True,inspect=True)
    assert not blobs() and not b['exists'] and not b['available'],b
    cycle('BCA')
    assert not blobs() and step('C',inspect=True)['exists']
    assert step('A',inspect=True)['exists'] and not step('B',inspect=True)['available']
    step('A',action='restore',sync=True)
    assert blobs()=={old}
    cycle('BC')
    assert last['B']['available']==1
    step('B',download=True)
    cycle('BCA')
    print('4. Real FB2 metadata edit, old replica rejoins, reading position retained')
    a=step('A',editTitle='Changed',pos=48,sync=True,inspect=True)
    new=a['hash']
    assert old!=new and blobs()=={new},(a,blobs())
    cycle('CBAABC')
    for who in 'BC':
        row=step(who,inspect=True)
        assert row['available']==0 and row['state']['pos']['progress']==48,row
        assert list(row['inventory'])==[new] and list(row['labels'].values())[0]['title']=='Changed',row
    assert blobs()=={new}
    print('5. Similar text needs confirmation, group without deleting either file')
    a=step('A',variant=True,sync=True,inspect=True)
    assert len(blobs())==2 and a['similar']==1,a
    variant=next(iter(blobs()-{new}))
    step('A',action='join',target=variant,to=new,sync=True)
    cycle('CBA')
    assert len(blobs())==2 and last['C']['available']==0
    step('A',action='restore',target=variant,sync=True)
    cycle('BC')
    assert last['B']['available']==1
    print('6. Everywhere, C offline, other variant intact')
    step('B',action='all',target=variant,sync=True)
    cycle('ACB')
    assert blobs()=={new}
    step('A',action='all',target=new,sync=True)
    assert not blobs()
    cycle('BCAABC')
    cycle(quiet=True)
    for who in 'ABC':
        row=step(who,inspect=True)
        assert not row['exists'] and not row['inventory'],row
    assert not blobs()
    print('7. File replaced in place and offline edit both survive deletion, no silent upload')
    for who in 'ABC':
        row=step(who,sample=True,suffix='   ',list=True,sync=True)
    assert blobs()=={row['hash']}
    step('C',select=True,replace=True)
    step('B',editTitle='Offline edit')
    step('A',action='all',sync=True)
    cycle('CBAABC')
    assert not blobs()
    assert not step('A',inspect=True)['exists']
    for who in 'BC':
        row=step(who,inspect=True)
        assert row['exists'] and row['hash'] not in blobs(),row
    print('PASS catalog',serials)

def handoffs():
    # 4 reading sessions across 3 devices. Exclude initial setup and final convergence.
    step('A',connect=True,create=False,minutes=10,pos=10,note='one',card='fruit',shelf=True,sync=True)
    assert step('B',connect=True,sync=True)['available']==1
    step('B',download=True)
    step('C',connect=True,create=False,sync=True)
    cycle()
    cycle('CBA',True)
    check(10,10,['one'],'fruit')
    report('setup')
    position=10
    for who in 'ABCA':
        row=step(who,cold=True,sync=True,auto=True)
        assert not row['conflicts'] and row['state']['pos']['progress']==position
        for i in range(10):step(who,pos=position+i+1)
        position+=10
        assert not step(who,minutes=15,sync=True,auto=True)['conflicts']
    report('4-sessions-8-exchanges')
    cycle('BCA')
    cycle(quiet=True)
    check(50,70,['one'],'fruit')
    report('last-convergence')
    print('PASS handoffs',serials)

def adb(dev,*args):
    return subprocess.check_output(['adb','-s',dev,*args],text=True).strip()
with ExitStack() as stack:
    server=stack.enter_context(socket.socket())
    server.bind(('127.0.0.1',0))
    server.listen(3)
    server.settimeout(35)
    processes=[]
    port=str(server.getsockname()[1])
    for role,dev in zip("ABC",serials):
        if not dev.startswith('emulator-') or adb(dev,'shell','getprop','ro.kernel.qemu')!='1':
            raise SystemExit('Disposable emulators only')
        adb(dev,'reverse','tcp:'+port,'tcp:'+port)
        stack.callback(adb,dev,'reverse','--remove','tcp:'+port)
        proc=subprocess.Popen(['adb','-s',dev,'shell','am','instrument','-w','-e','role',role,
            '-e','port',port,'-e','provider',provider,'ru.tapex.reader.debug.test/ru.readex.reader.ReplicaTest'])
        processes.append(proc)
        conn,_=server.accept()
        stack.enter_context(conn)
        conn.settimeout(60)
        stream=stack.enter_context(conn.makefile('rwb'))
        assert stream.readline().decode().strip()==role
        clients[role]=stream
    try:
        if '--catalog' in sys.argv:catalog()
        elif daily:handoffs()
        else:scenario()
    finally:
        for stream in clients.values():
            try:send(stream,dict(stop=True))
            except OSError:pass
        for proc in processes:proc.wait(timeout=15)
