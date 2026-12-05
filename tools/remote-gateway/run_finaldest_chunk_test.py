import sys,time,json
sys.path.insert(0,'/home/ryokuryu/exp/work/logistics/tools/remote-gateway')
from stability_harness import Harness,C,physical_items,OVERWORLD,NETHER
h=Harness('/home/ryokuryu/exp/work/rc1-acceptance/server')
h.rcon.connect()
ITEM='minecraft:diamond'
DEST=(NETHER,2001,64,-1)  # chest north of requester pipe, chunk (125,-1)

def loaded_at(pos):
    dim,x,y,z=pos
    return bool(h.dim_cmd(dim,f'execute if loaded {x} {y} {z} run time query gametime').strip())

def dest_count():
    try: return physical_items(h.data(DEST)).get(ITEM,0)
    except Exception: return -1

def drops_near(dim,x,y,z,r=8):
    out=h.dim_cmd(dim,f'execute if entity @e[type=minecraft:item,x={x},y={y},z={z},dx={r*2},dy=12,dz={r*2}] run time query gametime')
    return bool(out.strip())

res={}
h.cmd('tick rate 20')
h.build_core_rig()
# relocate destination chest to chunk (125,-1); west chest becomes air
h.dim_cmd(NETHER,'setblock 2000 64 0 minecraft:air')
h.dim_cmd(NETHER,'setblock 2001 64 -1 minecraft:chest')
# destination chunk is outside the rig forceload (z 0..2); load it explicitly for the control phase
h.dim_cmd(NETHER,'forceload add 1999 -16 2003 -1')
time.sleep(1)
h.fill('central_chest',[(ITEM,64)]*2)
h.configure_requester(ITEM,128)
# CONTROL: delivery must start into the relocated chest (proves direction auto-detect)
end=time.time()+30; control=False; t0=time.time()
while time.time()<end:
    n=dest_count()
    if n>0: control=True; break
    time.sleep(.25)
res['control_delivery_started']=control
res['control_count']=dest_count()
print('control started:',control,'count:',res['control_count'],flush=True)
if control:
    # UNLOAD only the destination chunk mid-delivery
    h.dim_cmd(NETHER,'forceload remove 1999 -16 2003 -1')
    end=time.time()+8; unloaded=False
    while time.time()<end:
        if not loaded_at(DEST): unloaded=True; break
        time.sleep(.3)
    time.sleep(1)
    edge_loaded=bool(h.dim_cmd(NETHER,f'execute if loaded 2003 64 0 run time query gametime').strip())
    drops_mid=drops_near(NETHER,2001,60,-2) or drops_near(OVERWORLD,2002,-61,0)
    cnt_before=dest_count()  # read may fail if truly unloaded; -1 acceptable
    time.sleep(3)
    # RELOAD
    h.dim_cmd(NETHER,'forceload add 1999 -16 2003 -1')
    time.sleep(1)
    end=time.time()+60; done=False; best=0
    while time.time()<end:
        n=dest_count(); best=max(best,n)
        if n>=128: done=True; break
        time.sleep(.3)
    h.clear_requester(); time.sleep(1)
    au=h.audit()
    total=(au['totals'] or {}).get(ITEM,0)+max(dest_count(),0)-dest_count() if False else (au['totals'] or {}).get(ITEM,0)
    # audit() may not include DEST; compute explicitly
    total=(au['totals'] or {}).get(ITEM,0)
    dc=dest_count()
    if dc>0 and ITEM not in str(au['blocks'].get('requester_chest',{})):
        pass
    # simpler conservation: sum every diamond we can find anywhere
    drops_end=drops_near(NETHER,2001,60,-2) or drops_near(OVERWORLD,2002,-61,0)
    res.update(dest_unloaded=unloaded,edge_stayed_loaded=edge_loaded,drops_while_unloaded=drops_mid,
               drops_at_end=drops_end,delivered=done,best=best,audit_total=total,dest_final=dc)
    res['pass']=bool(done and unloaded and edge_loaded and not drops_mid and not drops_end)
    print(json.dumps(res,indent=1),flush=True)
h.rcon.close()
json.dump(res,open('/tmp/rc7-finaldest-test.json','w'),indent=2)
print('PASS' if res.get('pass') else 'FAIL/INCOMPLETE')
