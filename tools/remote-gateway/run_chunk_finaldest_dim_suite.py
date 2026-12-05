#!/usr/bin/env python3
"""Final-destination-only chunk unload and cross-dimension in-flight unload tests."""
import json,sys,time
from pathlib import Path
sys.path.insert(0,str(Path(__file__).parent))
from stability_harness import Harness,C,physical_items,OVERWORLD,NETHER
from run_restart_suite import prep_basic,final_wait,snap,count,ITEM
SERVER='/home/ryokuryu/exp/work/rc1-acceptance/server'; OUT=Path('/tmp/rc7-chunk-finaldest-dim.json')

# Remote final destination in the nether, chunk 126 (x 2016-2031) — separate from the
# edge gateway chunk 125 (x 2000-2015).
RPIPE=(NETHER,2017,64,0)
RCHEST=(NETHER,2018,64,0)

def loaded_at(h,pos):
 dim,x,y,z=pos
 return bool(h.dim_cmd(dim,f'execute if loaded {x} {y} {z} run time query gametime').strip())

def loaded(h,name): return loaded_at(h,C[name])

def unload_wait_pos(h,pos,timeout=8):
 end=time.time()+timeout
 while time.time()<end:
  if not loaded_at(h,pos): return True
  time.sleep(.3)
 return False

def drops_near(h,dim,x,y,z,r=8):
 out=h.dim_cmd(dim,f'execute if entity @e[type=minecraft:item,x={x},y={y},z={z},dx={r*2},dy=12,dz={r*2}] run time query gametime')
 return bool(out.strip())

def build_remote_extension(h):
 # Pipe line east from edge_pipe chunk into chunk 126, then a remote requester+chest.
 for x in range(2004,2017):
  h.dim_cmd(NETHER,f'setblock {x} 64 0 logistics:pipe/basic_logistics_pipe')
 h.dim_cmd(NETHER,'setblock 2017 64 0 logistics:pipe/requester_logistics_pipe')
 h.dim_cmd(NETHER,'setblock 2018 64 0 minecraft:chest')
 h.dim_cmd(NETHER,'forceload add 2016 0 2031 15')

def configure_remote_requester(h,item,amount):
 nbt=f'{{LogisticsData:{{ModuleState:{{requestermodule:{{requests:{{"0":{{item:"{item}",amount:{amount}}}}}}}}}}}}}'
 h.dim_cmd(NETHER,f'data merge block 2017 64 0 {nbt}')

def clear_remote_requester(h):
 h.dim_cmd(NETHER,'data merge block 2017 64 0 {LogisticsData:{ModuleState:{requestermodule:{requests:{}}}}}')

def remote_chest_count(h,item):
 try: return physical_items(h.data(RCHEST)).get(item,0)
 except Exception: return 0

def final_wait_remote(h,item,amount,timeout=60):
 end=time.time()+timeout; best=0
 while time.time()<end:
  n=remote_chest_count(h,item); best=max(best,n)
  if n>=amount:
   clear_remote_requester(h); time.sleep(1.0)
   return True,best
  time.sleep(.3)
 clear_remote_requester(h)
 return False,best

def test_final_destination_only(h):
 """Unload only the chunk holding the final delivery destination; edge stays loaded."""
 h.cmd('tick rate 20')
 h.build_core_rig()
 build_remote_extension(h)
 h.fill('central_chest',[(ITEM,64)]*2)
 configure_remote_requester(h,ITEM,128)
 time.sleep(2.5)  # let cargo leave the central network and head cross-dimension
 # Unload ONLY nether chunk 126 (final destination), keep edge chunk 125 force-loaded.
 h.dim_cmd(NETHER,'forceload remove 2016 0 2031 15')
 unloaded=unload_wait_pos(h,RPIPE)
 time.sleep(1.5)
 edge_loaded=loaded(h,'edge')
 pipe_loaded=loaded_at(h,(NETHER,2010,64,0))
 drops_while_unloaded=drops_near(h,NETHER,2002,64,0) or drops_near(h,OVERWORLD,2002,-60,0)
 time.sleep(3)
 # reload
 h.dim_cmd(NETHER,'forceload add 2016 0 2031 15')
 time.sleep(1)
 ok,best=final_wait_remote(h,ITEM,128)
 audit=h.audit()
 total=(audit['totals'] or {}).get(ITEM,0)+remote_chest_count(h,ITEM)
 drops_end=drops_near(h,NETHER,2002,64,0) or drops_near(h,OVERWORLD,2002,-60,0)
 passed=bool(ok and unloaded and edge_loaded and pipe_loaded and total==128 and not drops_while_unloaded and not drops_end)
 return {'pass':passed,'delivered':ok,'best':best,'dest_unloaded':unloaded,
         'edge_stayed_loaded':edge_loaded,'pipe_stayed_loaded':pipe_loaded,
         'drops_while_unloaded':drops_while_unloaded,'drops_at_end':drops_end,
         'physical_total':total}

def test_cross_dimension_inflight(h):
 """Unload gateway chunks in BOTH dimensions while cargo is actively in transit."""
 prep_basic(h,ITEM,128)
 # wait for cargo to be genuinely in flight inside the pipe network / gateways
 end=time.time()+20; inflight=False
 while time.time()<end:
  s=snap(h)
  moving=sum(count(s,k,ITEM) for k in ('central_pipe','hub','edge','edge_pipe'))
  if moving>0:
   inflight=True; break
  if count(s,'requester_chest',ITEM)>=128:
   break
  time.sleep(.08)
 if not inflight:
  # cargo may have been instant; retry acceptable as inconclusive marker
  pass
 h.dim_cmd(OVERWORLD,'forceload remove 2000 0 2004 2')
 h.dim_cmd(NETHER,'forceload remove 2000 0 2004 2')
 hub_unloaded=unload_wait_pos(h,C['hub'])
 edge_unloaded=unload_wait_pos(h,C['edge'])
 time.sleep(3)
 drops_while_unloaded=drops_near(h,NETHER,2002,64,0) or drops_near(h,OVERWORLD,2002,-60,0)
 h.forceload(True)
 ok,post,best=final_wait(h,ITEM,128,timeout=60)
 audit=h.audit()
 total=(audit['totals'] or {}).get(ITEM,0)
 passed=bool(ok and inflight and hub_unloaded and edge_unloaded and total==128 and not drops_while_unloaded)
 return {'pass':passed,'delivered':ok,'best':best,'inflight':inflight,
         'hub_unloaded':hub_unloaded,'edge_unloaded':edge_unloaded,
         'drops_while_unloaded':drops_while_unloaded,'physical_total':total}

def main():
 h=Harness(SERVER); out={}
 with h.rcon:
  h.rcon.connect()
  for name,fn in [('final_destination_only',test_final_destination_only),
                  ('cross_dimension_inflight',test_cross_dimension_inflight)]:
   print('SCENARIO',name,flush=True)
   try: out[name]=fn(h)
   except Exception as e: out[name]={'exception':repr(e),'pass':False}
   print(name,'PASS' if out[name].get('pass') else 'FAIL',flush=True)
   try:
    h.clear_requester(); clear_remote_requester(h); h.cmd('save-all flush')
   except Exception: pass
 OUT.write_text(json.dumps(out,indent=2))
 print(json.dumps({k:v.get('pass') for k,v in out.items()},indent=2))
if __name__=='__main__': main()
