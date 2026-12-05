#!/usr/bin/env python3
"""Focused edge->central export conservation stress test without factory crafting disturbances."""
import argparse,json,sys,time
from collections import Counter
from pathlib import Path
import stability_harness as sh
from stability_harness import Harness,C,physical_items
from run_restart_suite import snap,count,gametick
from run_long_factory import shift_coords,fill_empty,clear_inventory,drops_present

def run(args):
    shift_coords(args.base_x)
    h=Harness(args.server); ledger={'external_in':{},'external_out':{},'events':[]}
    with h.rcon:
        h.cmd('tick rate 20'); pair=f'rc7-export-{args.label}-{args.base_x}-{int(time.time())}'
        h.build_core_rig(pair=pair); h.build_central_processing(); h.configure_sink_default(True); h.build_branch_modules()
        h.fill('extractor_chest',[('minecraft:cobblestone',64)]*9)
        time.sleep(.5)
        h.kill_drops(); time.sleep(.2); h.kill_drops()
        initial=h.audit(); initial_drops=drops_present(h)
        h.power_extractor(); h.configure_extractor_direction(3)
        start=gametick(h); wall=time.time(); h.cmd(f'tick rate {args.rate}')
        last=0
        while gametick(h)-start<args.ticks and time.time()-wall<args.wall_guard:
            now=gametick(h); s=snap(h)
            if time.time()-last>args.interval:
                if count(s,'central_sink_chest','minecraft:cobblestone')>=64:
                    clear_inventory(h,'central_sink_chest',ledger,now,'consume_exported_cobblestone'); last=time.time()
                if count(s,'extractor_chest','minecraft:cobblestone')<64:
                    n=fill_empty(h,'extractor_chest','minecraft:cobblestone',9,ledger)
                    if n: ledger['events'].append({'tick':now,'event':'insert_cobblestone','amount':n}); last=time.time()
            time.sleep(args.poll_interval)
        endtick=gametick(h); wall_seconds=time.time()-wall
        h.cmd('tick rate 1000')
        # Stop further extraction, then drain what is already committed.
        dim,x,y,z=C['extractor_pipe']
        h.dim_cmd(dim,f'data remove block {x} {y} {z} LogisticsData.ModuleState."module.22222222-2222-2222-2222-222222222222.advancedextractormodule".extract_direction')
        time.sleep(args.settle_seconds)
        final=h.audit(); final_drops=drops_present(h); h.cmd('tick rate 20'); h.forceload(False)
    ii=Counter(initial['totals']); ff=Counter(final['totals']); ein=Counter(ledger['external_in']); eout=Counter(ledger['external_out'])
    lhs=ii['minecraft:cobblestone']+ein['minecraft:cobblestone']; rhs=ff['minecraft:cobblestone']+eout['minecraft:cobblestone']
    out={'measured_ticks':endtick-start,'wall_seconds':wall_seconds,'average_tps':(endtick-start)/wall_seconds if wall_seconds else 0,'initial':ii['minecraft:cobblestone'],'input':ein['minecraft:cobblestone'],'final':ff['minecraft:cobblestone'],'output':eout['minecraft:cobblestone'],'lhs':lhs,'rhs':rhs,'conservation_pass':lhs==rhs,'drops':final_drops,'initial_drops':initial_drops,'ledger':ledger,'final_blocks':final['blocks'],'pass':lhs==rhs and not final_drops and not initial_drops}
    Path(args.output).write_text(json.dumps(out,indent=2)); print(json.dumps(out,indent=2))

def main():
    ap=argparse.ArgumentParser(); ap.add_argument('--server',default='/home/ryokuryu/exp/work/rc1-acceptance/server'); ap.add_argument('--ticks',type=int,default=5000); ap.add_argument('--rate',type=int,default=200); ap.add_argument('--base-x',type=int,default=3700); ap.add_argument('--label',default='stress'); ap.add_argument('--output',default='/tmp/rc7-export-stress.json'); ap.add_argument('--interval',type=float,default=1.0); ap.add_argument('--poll-interval',type=float,default=.5); ap.add_argument('--settle-seconds',type=float,default=10); ap.add_argument('--wall-guard',type=float,default=120)
    run(ap.parse_args())
if __name__=='__main__': main()
