#!/usr/bin/env python3
"""72k-tick accelerated factory run with physical-inventory snapshots and external movement ledger."""
import json,sys,time
from pathlib import Path
sys.path.insert(0,str(Path(__file__).parent))
from stability_harness import Harness,C,physical_items
from run_restart_suite import snap,count,gametick
SERVER='/home/ryokuryu/exp/work/rc1-acceptance/server'; OUT=Path('/tmp/rc7-long-factory.json')

def clear_inventory(h,name,ledger):
 before=physical_items(h.data(C[name]))
 dim,x,y,z=C[name]; h.dim_cmd(dim,f'data remove block {x} {y} {z} Items')
 for k,v in before.items(): ledger['external_out'][k]=ledger['external_out'].get(k,0)+v
 return before

def fill_cobble(h,ledger):
 # nine stacks externally inserted into the extractor source chest
 h.fill('extractor_chest',[('minecraft:cobblestone',64)]*9)
 ledger['external_in']['minecraft:cobblestone']=ledger['external_in'].get('minecraft:cobblestone',0)+576

def main():
 h=Harness(SERVER); ledger={'external_in':{},'external_out':{},'events':[]}
 with h.rcon:
  h.cmd('tick rate 20'); h.build_core_rig(); h.build_central_processing(); h.build_branch_modules()
  # central stock: logs for chained/continuous crafting, diamonds for exact-stock/supplier traffic
  h.fill('central_chest',[('minecraft:oak_log',64)]*9+[('minecraft:diamond',64)]*9)
  fill_cobble(h,ledger)
  h.configure_crafter('minecraft:oak_log','minecraft:oak_planks',4)
  h.configure_requester('minecraft:oak_planks',576)
  h.configure_supplier('minecraft:diamond',64)
  time.sleep(2)
  initial=h.audit(); start=gametick(h); wall=time.time(); h.cmd('tick rate 1000')
  power_cut=False
  while True:
   now=gametick(h); elapsed=now-start
   s=snap(h)
   # simulated consumption: products and supplied diamonds leave the closed system through the audit ledger
   if count(s,'requester_chest','minecraft:oak_planks')>=64:
    before=clear_inventory(h,'requester_chest',ledger); ledger['events'].append({'tick':now,'event':'consume_planks','items':before})
   if count(s,'supplier_chest','minecraft:diamond')>=32:
    before=clear_inventory(h,'supplier_chest',ledger); ledger['events'].append({'tick':now,'event':'consume_supplied_diamonds','items':before})
   if count(s,'extractor_chest','minecraft:cobblestone')<64:
    fill_cobble(h,ledger); ledger['events'].append({'tick':now,'event':'insert_cobblestone','amount':576})
   if not power_cut and elapsed>30000:
    h.energy('central_power',0); h.energy('edge_power',0); ledger['events'].append({'tick':now,'event':'power_cut'})
    time.sleep(4); h.energy('central_power'); h.energy('edge_power'); power_cut=True; ledger['events'].append({'tick':gametick(h),'event':'power_restored'})
   if elapsed>=72000: break
   if time.time()-wall>180: ledger['events'].append({'tick':now,'event':'wall_clock_guard'}); break
   time.sleep(2)
  endtick=gametick(h); h.cmd('tick rate 20'); h.clear_requester()
  # remove supplier request by clearing the chassis state for the scoped supplier module
  dim,x,y,z=C['supplier_pipe']; h.dim_cmd(dim,f'data remove block {x} {y} {z} LogisticsData.ModuleState.module.11111111-1111-1111-1111-111111111111.suppliermodule.supplies')
  time.sleep(10); final=h.audit()
  out={'start_tick':start,'end_tick':endtick,'measured_ticks':endtick-start,'wall_seconds':time.time()-wall,'initial':initial,'final':final,'ledger':ledger,'pass':endtick-start>=72000}
  OUT.write_text(json.dumps(out,indent=2)); print(json.dumps({k:out[k] for k in ['measured_ticks','wall_seconds','pass']},indent=2))
if __name__=='__main__': main()
