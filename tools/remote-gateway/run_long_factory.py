#!/usr/bin/env python3
"""Accelerated or normal-speed factory endurance run with item-conservation audit.

The rig is rebuilt in a clean isolated area for each run. Oak logs are chain-crafted centrally
(log -> planks -> crafting table), diamonds exercise Supplier restocking, and cobblestone is
extracted at the edge and exported to the central sink. External insertions/removals performed
by the harness are explicitly ledgered and are never confused with logistics losses.
"""
import argparse, json, re, sys, time
from collections import Counter
from pathlib import Path

# The coordinate table is deliberately mutable so each invocation can use a pristine area.
import stability_harness as sh
from stability_harness import Harness, C, physical_items, OVERWORLD, NETHER
from run_restart_suite import snap,count,gametick

def shift_coords(base_x):
    delta=base_x-2000
    for key,(dim,x,y,z) in list(C.items()):
        C[key]=(dim,x+delta,y,z)

def item_slots(data):
    return {entry.get('Slot'):entry for entry in (data.get('Items') or []) if isinstance(entry,dict)}

def fill_empty(h,name,item,stacks,ledger,slot_start=0):
    dim,x,y,z=C[name]
    # Freeze while measuring and filling empty slots. At high tick rates a delivery/extraction
    # can otherwise race the read and an item-replace operation can overwrite unledgered cargo.
    h.cmd('tick freeze')
    data=h.data(C[name]); occupied=item_slots(data); inserted=0
    for slot in range(slot_start,slot_start+stacks):
        if slot in occupied: continue
        h.dim_cmd(dim,f'item replace block {x} {y} {z} container.{slot} with {item} 64')
        inserted+=64
    h.cmd('tick unfreeze')
    if inserted:
        ledger['external_in'][item]=ledger['external_in'].get(item,0)+inserted
    return inserted

def clear_inventory(h,name,ledger,tick,event):
    # Freeze so a delivery cannot arrive between the measurement read and the destructive
    # simulated consumption; that pair must be atomic for the external-movement ledger.
    h.cmd('tick freeze')
    before=physical_items(h.data(C[name]))
    dim,x,y,z=C[name]; h.dim_cmd(dim,f'data remove block {x} {y} {z} Items')
    h.cmd('tick unfreeze')
    for k,v in before.items(): ledger['external_out'][k]=ledger['external_out'].get(k,0)+v
    if before: ledger['events'].append({'tick':tick,'event':event,'items':dict(before)})
    return before

def fill_full(h,name,item,ledger,tick):
    dim,x,y,z=C[name]; added=0
    h.cmd('tick freeze')
    existing=item_slots(h.data(C[name]))
    for slot in range(27):
        if slot in existing: continue
        h.dim_cmd(dim,f'item replace block {x} {y} {z} container.{slot} with {item} 64')
        added+=64
    h.cmd('tick unfreeze')
    if added:
        ledger['external_in'][item]=ledger['external_in'].get(item,0)+added
        ledger['events'].append({'tick':tick,'event':'fill_destination_full','item':item,'amount':added})
    return added

def drop_counts(h):
    """Count loose item entities currently inside the rig, without loading new chunks."""
    counts=Counter()
    for dim,y1,y2 in ((OVERWORLD,-61,-50),(NETHER,62,70)):
        pts=[p for p in C.values() if p[0]==dim]
        x1=min(p[1] for p in pts)-4; x2=max(p[1] for p in pts)+4
        z1=min(p[3] for p in pts)-4; z2=max(p[3] for p in pts)+4
        sel=f'@e[type=minecraft:item,x={x1},y={y1},z={z1},dx={x2-x1},dy={y2-y1},dz={z2-z1}]'
        out=h.cmd(f'execute in {dim} as {sel} run data get entity @s Item')
        for body in re.findall(r'\{([^{}]*)\}', out):
            cm=re.search(r'count:\s*(\d+)', body)
            im=re.search(r'id:\s*"([^"]+)"', body)
            if cm and im: counts[im.group(1)] += int(cm.group(1))
    return counts

def drops_present(h):
    return bool(drop_counts(h))

def settle_report(h):
    reasons=[]
    pipe_blocks=['central_provider','central_pipe','crafting_pipe','crafting_pipe2','central_sink_pipe','edge_pipe','requester','supplier_pipe','extractor_pipe']
    try:
        for name in pipe_blocks:
            items=physical_items(h.data(C[name]))
            if items: reasons.append(f'{name}:transit={dict(items)}')
        for name in ['crafting_pipe','crafting_pipe2']:
            ms=((h.data(C[name]).get('LogisticsData') or {}).get('ModuleState') or {}).get('craftingmodule') or {}
            if ms.get('queue'): reasons.append(f'{name}:crafting_queue={len(ms.get("queue") or [])}')
        ms=((h.data(C['central_provider']).get('LogisticsData') or {}).get('ModuleState') or {}).get('providermodule') or {}
        if ms.get('dispatch_queue'): reasons.append(f'provider:dispatch_queue={len(ms.get("dispatch_queue") or [])}')
        hub_items=physical_items(h.data(C['hub'])); edge_items=physical_items(h.data(C['edge']))
        if hub_items: reasons.append(f'hub:physical={dict(hub_items)}')
        if edge_items: reasons.append(f'edge:physical={dict(edge_items)}')
        edge=(h.data(C['edge']).get('LogisticsData') or {})
        if ((edge.get('forward') or {}).get('entries')): reasons.append('edge:forward_entries')
    except Exception as exc:
        reasons.append('inspection_error:'+repr(exc))
    return not reasons,reasons

def logistics_settled(h):
    return settle_report(h)[0]

def wait_settled(h,timeout=120):
    end=time.time()+timeout
    while time.time()<end:
        if logistics_settled(h): return True
        time.sleep(1)
    return False

def conservation(initial,final,ledger):
    ii=Counter(initial['totals']); ff=Counter(final['totals'])
    ein=Counter(ledger['external_in']); eout=Counter(ledger['external_out'])
    checks={}
    for item in ('minecraft:cobblestone','minecraft:diamond'):
        lhs=ii[item]+ein[item]; rhs=ff[item]+eout[item]
        checks[item]={'initial+input':lhs,'final+output':rhs,'pass':lhs==rhs,'initial':ii[item],'input':ein[item],'final':ff[item],'output':eout[item]}
    # Chain equations for log -> 4 planks and 4 planks -> table. Generated tables are measured
    # from final/external table copies; the plank equation then verifies the intermediate exactly.
    tables_generated=ff['minecraft:crafting_table']+eout['minecraft:crafting_table']-ii['minecraft:crafting_table']-ein['minecraft:crafting_table']
    log_consumed=ii['minecraft:oak_log']+ein['minecraft:oak_log']-ff['minecraft:oak_log']-eout['minecraft:oak_log']
    planks_lhs=ii['minecraft:oak_planks']+ein['minecraft:oak_planks']+4*log_consumed
    planks_rhs=ff['minecraft:oak_planks']+eout['minecraft:oak_planks']+4*tables_generated
    checks['oak_chain']={'log_consumed':log_consumed,'tables_generated':tables_generated,'planks_lhs':planks_lhs,'planks_rhs':planks_rhs,'pass':log_consumed>=0 and tables_generated>=0 and planks_lhs==planks_rhs}
    checks['all_pass']=all(v['pass'] for v in checks.values() if isinstance(v,dict) and 'pass' in v)
    return checks

def run(args):
    shift_coords(args.base_x)
    out_path=Path(args.output)
    h=Harness(args.server); ledger={'external_in':{},'external_out':{},'events':[]}
    with h.rcon:
        h.cmd('tick rate 20')
        pair=f"rc7-long-{args.label}-{args.base_x}-{int(time.time())}"
        h.build_core_rig(pair=pair); h.build_central_processing(); h.configure_sink_default(True); h.build_branch_modules(install_extractor=False)
        # Initial physical state: central logs/diamonds and extractor-source cobblestone.
        h.fill('central_chest',[('minecraft:oak_log',64)]*9+[('minecraft:diamond',64)]*9)
        h.fill('extractor_chest',[('minecraft:cobblestone',64)]*9)
        # Let pipe networks, sinks and gateway fallback endpoints finish their initial
        # registration before the extractor is powered. This mirrors an established factory;
        # the measurement itself still starts only after the physical initial audit.
        time.sleep(3)
        # Breaking nether vegetation while clearing the rig can spawn environmental drops a tick
        # later. No logistics module is active yet, so anything loose now is pre-test debris and
        # must not be confused with cargo dropped by the factory under measurement.
        h.kill_drops(); time.sleep(.2); h.kill_drops()
        initial=h.audit(); initial_drop_counts=drop_counts(h); initial_drops=bool(initial_drop_counts)
        observed_drops=Counter(); drop_events=[]
        h.install_module("extractor_pipe", "logistics:pipe/extractor_module_mkiii", "22222222-2222-2222-2222-222222222222")
        h.power_extractor()
        h.configure_extractor_direction(3)
        h.configure_crafter('minecraft:oak_log','minecraft:oak_planks',4,'crafting_pipe')
        h.configure_crafter_grid({0:('minecraft:oak_planks',1),1:('minecraft:oak_planks',1),3:('minecraft:oak_planks',1),4:('minecraft:oak_planks',1)},'minecraft:crafting_table',1,'crafting_pipe2')
        h.configure_requester('minecraft:crafting_table',128)
        h.configure_supplier('minecraft:diamond',64)
        start=gametick(h); wall=time.time(); h.cmd(f'tick rate {args.rate}')
        power_cut=False; full_test=False; last_consumption=0.0
        while True:
            now=gametick(h)
            if now < start: time.sleep(.5); continue
            elapsed=now-start; s=snap(h)
            try:
                current_drops=drop_counts(h)
                for item,amount in current_drops.items():
                    if amount > observed_drops[item]:
                        drop_events.append({'tick':now,'item':item,'count':amount})
                        observed_drops[item]=amount
            except Exception:
                pass
            # Simulated consumption keeps the factory producing throughout the run.
            if time.time()-last_consumption>args.consume_interval:
                if count(s,'requester_chest','minecraft:crafting_table')>=16:
                    clear_inventory(h,'requester_chest',ledger,now,'consume_crafting_tables'); last_consumption=time.time()
                if count(s,'supplier_chest','minecraft:diamond')>=32:
                    clear_inventory(h,'supplier_chest',ledger,now,'consume_supplied_diamonds'); last_consumption=time.time()
                # Exported cobblestone is consumed from the central sink as factory output. Without
                # this, a single chest fills after 1,728 items and the export leg intentionally
                # backpressures forever, which is correct logistics behaviour but not a settleable run.
                if count(s,'central_sink_chest','minecraft:cobblestone')>=64:
                    clear_inventory(h,'central_sink_chest',ledger,now,'consume_exported_cobblestone'); last_consumption=time.time()
            # External raw-material feeds. Only empty slots are filled, so nothing is overwritten.
            if count(s,'central_chest','minecraft:oak_log')<64:
                n=fill_empty(h,'central_chest','minecraft:oak_log',9,ledger)
                if n: ledger['events'].append({'tick':now,'event':'insert_oak_logs','amount':n})
            if count(s,'extractor_chest','minecraft:cobblestone')<64:
                n=fill_empty(h,'extractor_chest','minecraft:cobblestone',9,ledger)
                if n: ledger['events'].append({'tick':now,'event':'insert_cobblestone','amount':n})
            # The first central diamond stock is allowed to hit zero (exact-stock exhaustion);
            # only then is more raw stock externally introduced so Supplier traffic continues.
            if count(s,'central_chest','minecraft:diamond')==0:
                n=fill_empty(h,'central_chest','minecraft:diamond',9,ledger,slot_start=9)
                if n: ledger['events'].append({'tick':now,'event':'insert_diamonds_after_exact_stock_empty','amount':n})
            if not power_cut and elapsed>args.ticks*0.35:
                h.energy('central_power',0); h.energy('edge_power',0); ledger['events'].append({'tick':now,'event':'power_cut'})
                time.sleep(args.power_cut_seconds); h.energy('central_power'); h.energy('edge_power'); power_cut=True
                ledger['events'].append({'tick':gametick(h),'event':'power_restored'})
            if not full_test and elapsed>args.ticks*0.65:
                clear_inventory(h,'requester_chest',ledger,now,'consume_before_full_destination_test')
                fill_full(h,'requester_chest','minecraft:stone',ledger,now)
                time.sleep(args.full_seconds)
                clear_inventory(h,'requester_chest',ledger,gametick(h),'empty_destination_after_full_test')
                full_test=True; ledger['events'].append({'tick':gametick(h),'event':'destination_freeAgain'})
            if elapsed>=args.ticks: break
            if time.time()-wall>args.wall_guard: ledger['events'].append({'tick':now,'event':'wall_clock_guard'}); break
            time.sleep(args.poll_interval)
        endtick=gametick(h); wall_seconds=time.time()-wall
        # Measurement is over; settle remaining committed work at high speed so a finite
        # backlog does not dominate wall time, then restore normal tick rate.
        h.cmd('tick rate 1000')
        # Close the continuous inputs for the settle phase. Requester routing does not depend
        # on its configured request slots, so removing that configuration stops new demand
        # without changing the terminal route of cargo already dispatched to this pipe. The
        # extractor is likewise direction-disabled so no new cobblestone enters the network.
        # Supplier routing also remains independent of its target configuration; leaving that
        # configuration in place lets a finite target-stock refill complete.
        h.clear_requester()
        dim,x,y,z=C['extractor_pipe']
        h.dim_cmd(dim,'data remove block %d %d %d LogisticsData.ModuleState."module.22222222-2222-2222-2222-222222222222.advancedextractormodule".extract_direction'%(x,y,z))
        # Drain only work that was already committed. Crafted-table consumption continues here
        # solely to make room in the finite requester chest for that existing backlog; every
        # removed item is still ledgered as external output. Raw materials are fed so committed
        # crafts and supplier target refill cannot starve during the drain.
        settle_end=time.time()+args.settle_seconds; settled=False
        while time.time()<settle_end:
            try:
                now=gametick(h); s=snap(h)
                if count(s,'requester_chest','minecraft:crafting_table')>=16:
                    clear_inventory(h,'requester_chest',ledger,now,'settle_consume_committed_crafting_tables')
                if count(s,'central_chest','minecraft:oak_log')<64:
                    n=fill_empty(h,'central_chest','minecraft:oak_log',9,ledger)
                    if n: ledger['events'].append({'tick':now,'event':'settle_insert_oak_logs','amount':n})
                if count(s,'central_chest','minecraft:diamond')==0:
                    n=fill_empty(h,'central_chest','minecraft:diamond',9,ledger,slot_start=9)
                    if n: ledger['events'].append({'tick':now,'event':'settle_insert_diamonds','amount':n})
            except Exception: pass
            if logistics_settled(h): settled=True; break
            time.sleep(.5)
        settle_ok,settle_reasons=settle_report(h)
        final=h.audit(); final_drop_counts=drop_counts(h); final_drops=bool(final_drop_counts)
        h.cmd('tick rate 20'); tickq=h.cmd('tick query')
        # Do not leave test chunks artificially loaded after measurement and audit.
        h.forceload(False)
    # Loose drops remain physical items for the conservation equation, but are separately a hard
    # acceptance failure. Counting them here prevents a dropped-then-present item from looking like
    # a logistics loss while still preserving the no-unintended-drops requirement.
    initial_for_conservation=json.loads(json.dumps(initial))
    final_for_conservation=json.loads(json.dumps(final))
    for item,amount in initial_drop_counts.items():
        initial_for_conservation['totals'][item]=initial_for_conservation['totals'].get(item,0)+amount
    for item,amount in final_drop_counts.items():
        final_for_conservation['totals'][item]=final_for_conservation['totals'].get(item,0)+amount
    cons=conservation(initial_for_conservation,final_for_conservation,ledger)
    measured=endtick-start
    out={'settled':settled,'settle_reasons':settle_reasons,'pair':pair,'label':args.label,'base_x':args.base_x,'rate_setting':args.rate,'start_tick':start,'end_tick':endtick,'measured_ticks':measured,'wall_seconds':wall_seconds,'average_tps':measured/wall_seconds if wall_seconds>0 else None,'tick_query_end':tickq,'initial':initial,'final':final,'ledger':ledger,'conservation':cons,'initial_drops_present':initial_drops,'final_drops_present':final_drops,'initial_drop_counts':dict(initial_drop_counts),'final_drop_counts':dict(final_drop_counts),'observed_drop_maxima':dict(observed_drops),'drop_events':drop_events,'pass':measured>=args.ticks and settled and cons['all_pass'] and not initial_drops and not final_drops and not observed_drops}
    out_path.write_text(json.dumps(out,indent=2))
    print(json.dumps({'measured_ticks':measured,'wall_seconds':round(wall_seconds,2),'average_tps':round(out['average_tps'] or 0,2),'conservation':cons,'settled':settled,'drops':final_drops,'observed_drops':dict(observed_drops),'pass':out['pass']},indent=2))

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument('--server',default='/home/ryokuryu/exp/work/rc1-acceptance/server')
    ap.add_argument('--ticks',type=int,default=72000)
    ap.add_argument('--rate',type=int,default=1000)
    ap.add_argument('--base-x',type=int,default=2100)
    ap.add_argument('--label',default='accelerated')
    ap.add_argument('--output',default='/tmp/rc7-long-factory.json')
    ap.add_argument('--poll-interval',type=float,default=2.0)
    ap.add_argument('--consume-interval',type=float,default=4.0)
    ap.add_argument('--power-cut-seconds',type=float,default=4.0)
    ap.add_argument('--full-seconds',type=float,default=4.0)
    ap.add_argument('--settle-seconds',type=float,default=120.0)
    ap.add_argument('--wall-guard',type=float,default=240.0)
    run(ap.parse_args())
if __name__=='__main__': main()
