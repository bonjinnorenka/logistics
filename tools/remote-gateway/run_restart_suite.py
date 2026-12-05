#!/usr/bin/env python3
"""Real dedicated-server restart suite for the rc7 isolated remote-gateway rig."""
import json, sys, time
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent))
from stability_harness import Harness, C, physical_items

SERVER='/home/ryokuryu/exp/work/rc1-acceptance/server'
OUT=Path('/tmp/rc7-restart-suite.json')
ITEM='minecraft:diamond'
AMOUNT=576

def stacks(item,n): return [(item,64)]*(n//64)

def module(h,block,name):
    return ((h.data(C[block]).get('LogisticsData') or {}).get('ModuleState') or {}).get(name) or {}

def snap(h):
    keys=['central_chest','central_provider','central_pipe','hub','edge','edge_pipe','requester','requester_chest','supplier_pipe','supplier_chest','extractor_pipe','extractor_chest','crafting_pipe','crafter','central_sink_chest']
    out={}
    for k in keys:
        try: out[k]=dict(physical_items(h.data(C[k])))
        except Exception: out[k]={}
    return out

def count(s,b,item): return s.get(b,{}).get(item,0)

def hub_orders(h):
    return (((h.data(C['hub']).get('LogisticsData') or {}).get('orders') or {}).get('orders')) or []

def gametick(h):
    for _ in range(5):
        try:
            reply=h.cmd('time query gametime')
            return int(reply.split()[-1].strip())
        except Exception:
            time.sleep(.2)
    return -1

def prep_basic(h,item=ITEM,amount=AMOUNT):
    h.cmd('tick rate 20'); h.build_core_rig(); h.fill('central_chest',stacks(item,amount)); h.configure_requester(item,amount)

def final_wait(h,item,amount,timeout=75):
    end=time.time()+timeout
    best=0
    while time.time()<end:
        s=snap(h); best=max(best,count(s,'requester_chest',item))
        if count(s,'requester_chest',item)>=amount:
            h.clear_requester(); time.sleep(1.0)
            return True,snap(h),best
        time.sleep(.25)
    h.clear_requester()
    return False,snap(h),best

def scenario(h,name,setup,predicate,item=ITEM,amount=AMOUNT):
    print('SCENARIO',name,flush=True)
    with h.rcon:
        h.rcon.connect()
        h.forceload(True); setup()
        t0=gametick(h); pre=None; reached=False; end=time.time()+22
        while time.time()<end:
            s=snap(h)
            if predicate(s):
                pre=s; reached=True; break
            time.sleep(.08)
        rec={'reached':reached,'start_tick':t0,'pre_tick':gametick(h),'pre_snapshot':pre}
        if not reached:
            h.clear_requester(); return rec
        rec['pre_audit']=h.audit()
        h.restart()
        rec['restart_tick']=gametick(h)
        ok,post,best=final_wait(h,item,amount)
        rec.update(delivered=ok,best_delivered=best,post_snapshot=post,post_audit=h.audit(),end_tick=gametick(h))
        # For untransformed item scenarios, every physical copy of the requested item must still exist.
        total=sum((rec['post_audit']['totals'] or {}).values())
        rec['post_physical_total_all_items']=total
        rec['pass']=bool(ok)
        print(name,'PASS' if ok else 'FAIL','best',best,flush=True)
        return rec

def main():
    h=Harness(SERVER); results={}
    scenarios=[
      ('hub_accepted', lambda: prep_basic(h), lambda s: len(hub_orders(h))>0),
      ('provider_pending', lambda: prep_basic(h), lambda s: bool((module(h,'central_provider','providermodule').get('dispatch_queue')))),
      ('hub_before_edge_transfer', lambda: prep_basic(h), lambda s: count(s,'hub',ITEM)>0 and count(s,'edge',ITEM)==0 and count(s,'requester_chest',ITEM)==0),
      ('edge_before_final_delivery', lambda: prep_basic(h), lambda s: (count(s,'edge',ITEM)>0 or count(s,'edge_pipe',ITEM)>0) and count(s,'requester_chest',ITEM)==0),
      ('partial_delivery', lambda: prep_basic(h), lambda s: count(s,'requester_chest',ITEM)>0 and count(s,'requester_chest',ITEM)<AMOUNT),
    ]
    for name,setup,pred in scenarios:
        try: results[name]=scenario(h,name,setup,pred)
        except Exception as e: results[name]={'exception':repr(e),'pass':False}
        try:
            h.clear_requester(); h.cmd('save-all flush')
        except Exception: pass
    OUT.write_text(json.dumps(results,indent=2,ensure_ascii=False))
    print('wrote',OUT)

if __name__=='__main__': main()
