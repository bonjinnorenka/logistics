#!/usr/bin/env python3
"""Additional real-server restart scenarios: crafter, supplier restock, export, abnormal kill.

The abnormal-kill scenario saves a consistent baseline first, then SIGKILLs the dedicated
server while delivery is in progress. Pre-kill progress after that flush is not authoritative
because Minecraft is allowed to roll it back; the acceptance check is recovery to exactly one
physical copy of every requested item after restart, with no duplication, loss, or permanent
order stall.
"""
import json,sys,time,subprocess,os,signal
from pathlib import Path
sys.path.insert(0,str(Path(__file__).parent))
from stability_harness import Harness,C,physical_items
from run_restart_suite import snap,count,gametick,final_wait

SERVER='/home/ryokuryu/exp/work/rc1-acceptance/server'
OUT=Path('/tmp/rc7-restart-extra-suite.json')

def wait_count(h,block,item,amount,timeout=60,at_least=True):
    end=time.time()+timeout
    while time.time()<end:
        try:
            n=physical_items(h.data(C[block])).get(item,0)
            if (n>=amount if at_least else n==amount): return True,n
        except Exception: pass
        time.sleep(.25)
    return False,n if 'n' in locals() else 0

def total_item(audit,item): return (audit.get('totals') or {}).get(item,0)

def settle_brief(h,seconds=8):
    time.sleep(seconds); return h.audit()

def scenario_crafter(h):
    pair=f'rc7-restart-crafter-{int(time.time())}'
    h.build_core_rig(pair=pair); h.build_central_processing(); h.configure_sink_default(True)
    h.fill('central_chest',[('minecraft:oak_log',64)]*9)
    h.configure_crafter('minecraft:oak_log','minecraft:oak_planks',4,'crafting_pipe')
    h.configure_requester('minecraft:oak_planks',128)
    h.cmd('tick rate 5')
    reached=False; pre={}; end=time.time()+25
    while time.time()<end:
        try:
            ms=((h.data(C['crafting_pipe']).get('LogisticsData') or {}).get('ModuleState') or {}).get('craftingmodule') or {}
            crafter_items=physical_items(h.data(C['crafter']))
            if ms.get('queue') or crafter_items.get('minecraft:oak_log',0)>0:
                reached=True; pre={'crafting_queue':len(ms.get('queue') or []),'crafter_items':dict(crafter_items)}; break
        except Exception: pass
        time.sleep(.05)
    rec={'reached':reached,'pre':pre}
    if reached:
        h.cmd('tick rate 20'); h.restart()
        ok,post,best=final_wait(h,'minecraft:oak_planks',128,timeout=70)
        rec.update(delivered=ok,best=best,post=post,audit=h.audit(),passed=ok)
    h.cmd('tick rate 20'); h.clear_requester(); return rec

def scenario_supplier(h):
    pair=f'rc7-restart-supplier-{int(time.time())}'
    h.build_core_rig(pair=pair); h.build_branch_modules()
    h.fill('central_chest',[('minecraft:diamond',64)]*9)
    h.configure_supplier('minecraft:diamond',64)
    # Let the first automatic restock complete, consume it externally, then catch the next restock mid-flight.
    ok,n=wait_count(h,'supplier_chest','minecraft:diamond',64,timeout=45)
    rec={'initial_restock':ok,'initial_count':n}
    if not ok: return rec
    h.cmd('tick freeze')
    before=physical_items(h.data(C['supplier_chest'])).get('minecraft:diamond',0)
    dim,x,y,z=C['supplier_chest']; h.dim_cmd(dim,f'data remove block {x} {y} {z} Items')
    h.cmd('tick unfreeze')
    rec['external_removed']=before
    h.cmd('tick rate 5')
    reached=False; pre={}; end=time.time()+25
    while time.time()<end:
        try:
            s=snap(h); n=count(s,'supplier_chest','minecraft:diamond')
            edge=count(s,'edge','minecraft:diamond')+count(s,'edge_pipe','minecraft:diamond')+count(s,'supplier_pipe','minecraft:diamond')
            hub=count(s,'hub','minecraft:diamond')
            if (n>0 and n<64) or edge>0 or hub>0:
                reached=True; pre={'supplier_chest':n,'edge_path':edge,'hub':hub}; break
        except Exception: pass
        time.sleep(.05)
    rec.update(reached=reached,pre=pre)
    if reached:
        h.cmd('tick rate 20'); h.restart()
        ok,n=wait_count(h,'supplier_chest','minecraft:diamond',64,timeout=70)
        audit=settle_brief(h,8)
        total=total_item(audit,'minecraft:diamond')
        rec.update(restocked=ok,final_count=n,audit=audit,physical_total=total,
                   conservation_expected=576-before,conservation_pass=total==576-before,passed=ok and total==576-before)
    h.cmd('tick rate 20'); return rec

def scenario_export(h):
    pair=f'rc7-restart-export-{int(time.time())}'
    h.build_core_rig(pair=pair); h.build_central_processing(); h.configure_sink_default(True); h.build_branch_modules(); h.power_extractor(); h.configure_extractor_direction(3)
    h.fill('extractor_chest',[('minecraft:cobblestone',64),('minecraft:cobblestone',64)])
    h.cmd('tick rate 5')
    reached=False; pre={}; end=time.time()+25
    while time.time()<end:
        try:
            s=snap(h); edge=count(s,'edge','minecraft:cobblestone'); ep=count(s,'edge_pipe','minecraft:cobblestone'); hub=count(s,'hub','minecraft:cobblestone')
            if edge>0 or ep>0 or hub>0:
                reached=True; pre={'edge':edge,'edge_pipe':ep,'hub':hub}; break
        except Exception: pass
        time.sleep(.05)
    rec={'reached':reached,'pre':pre}
    if reached:
        h.cmd('tick rate 20'); h.restart()
        ok,n=wait_count(h,'central_sink_chest','minecraft:cobblestone',128,timeout=80)
        audit=settle_brief(h,8); total=total_item(audit,'minecraft:cobblestone')
        rec.update(delivered=ok,central_count=n,audit=audit,physical_total=total,conservation_pass=total==128,passed=ok and total==128)
    h.cmd('tick rate 20'); return rec

def server_listener_pid():
    try:
        out=subprocess.check_output(['lsof','-nP','-iTCP:25565','-sTCP:LISTEN','-t'],text=True,stderr=subprocess.DEVNULL)
        for line in out.splitlines():
            if line.strip().isdigit(): return int(line.strip())
    except Exception:
        pass
    return 0

def scenario_abnormal_kill(h):
    pair=f'rc7-restart-kill-{int(time.time())}'
    h.build_core_rig(pair=pair)
    h.fill('central_chest',[('minecraft:diamond',64)]*9)
    h.configure_requester('minecraft:diamond',576)
    h.cmd('save-all flush')
    saved_audit=h.audit()
    saved_tick=gametick(h)
    # Let real post-save delivery progress accumulate, then kill the process without giving it
    # another save opportunity. Anything after the flush may legitimately roll back.
    time.sleep(3)
    prekill_tick=gametick(h)
    prekill=snap(h)
    pid=server_listener_pid()
    rec={'saved_tick':saved_tick,'prekill_tick':prekill_tick,'prekill_snapshot':prekill,'pid':pid}
    if not pid:
        rec.update(passed=False,error='server listener pid not found'); return rec
    os.kill(pid,signal.SIGKILL)
    end=time.time()+10
    while time.time()<end:
        try:
            os.kill(pid,0); time.sleep(.1)
        except ProcessLookupError:
            break
    try: h.rcon.close()
    except Exception: pass
    h.start(); h.forceload(True)
    rec['restart_tick']=gametick(h)
    ok,post,best=final_wait(h,'minecraft:diamond',576,timeout=90)
    audit=settle_brief(h,8)
    total=total_item(audit,'minecraft:diamond')
    rec.update(delivered=ok,best=best,post=post,audit=audit,physical_total=total,
               conservation_pass=total==576,
               note='post-flush pre-kill progress may legitimately roll back after SIGKILL',
               passed=ok and total==576)
    return rec

def main():
    h=Harness(SERVER); out={}
    with h.rcon:
        h.cmd('tick rate 20')
        for name,fn in [('crafter_processing',scenario_crafter),('supplier_restocking',scenario_supplier),('edge_to_central_export',scenario_export),('abnormal_sigkill',scenario_abnormal_kill)]:
            try: out[name]=fn(h)
            except Exception as e: out[name]={'exception':repr(e),'passed':False}
            try: h.clear_requester(); h.cmd('save-all flush'); h.forceload(False)
            except Exception: pass
    OUT.write_text(json.dumps(out,indent=2))
    print(json.dumps({k:v.get('passed') for k,v in out.items()},indent=2))
if __name__=='__main__': main()
