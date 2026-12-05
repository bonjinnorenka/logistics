#!/usr/bin/env python3
"""Real chunk unload/reload checks for the isolated rc7 gateway rig."""
import json,sys,time
from pathlib import Path
sys.path.insert(0,str(Path(__file__).parent))
from stability_harness import Harness,C,physical_items,OVERWORLD,NETHER
from run_restart_suite import prep_basic,final_wait,snap,count,ITEM
SERVER='/home/ryokuryu/exp/work/rc1-acceptance/server'; OUT=Path('/tmp/rc7-chunk-suite.json')

def loaded(h,name):
 # `execute if loaded` does not load the chunk as a side effect; `time query` is used
 # only because it produces observable command feedback when the condition passes.
 dim,x,y,z=C[name]
 return bool(h.dim_cmd(dim,f'execute if loaded {x} {y} {z} run time query gametime').strip())

def unload_wait(h,name):
 end=time.time()+8
 while time.time()<end:
  if not loaded(h,name): return True
  time.sleep(.3)
 return False

def one(h,mode):
 prep_basic(h,ITEM,128); time.sleep(1.0)
 if mode in ('hub','both'): h.dim_cmd(OVERWORLD,'forceload remove 2000 0 2004 2')
 if mode in ('edge','both'): h.dim_cmd(NETHER,'forceload remove 2000 0 2004 2')
 time.sleep(2)
 checks={}
 if mode in ('hub','both'): checks['hub_unloaded']=unload_wait(h,'hub')
 if mode in ('edge','both'): checks['edge_unloaded']=unload_wait(h,'edge')
 time.sleep(2)
 h.forceload(True)
 ok,post,best=final_wait(h,ITEM,128,timeout=45)
 return {'mode':mode,'checks':checks,'delivered':ok,'best':best,'pass':ok and all(checks.values()),'audit':h.audit()}

def main():
 h=Harness(SERVER); out={}
 with h.rcon:
  h.cmd('logistics debug network true')
  for mode in ['hub','edge','both']:
   try: out[mode]=one(h,mode)
   except Exception as e: out[mode]={'exception':repr(e),'pass':False}
  # repeated edge unload/reload during three independent orders
  reps=[]
  for i in range(3):
   try:
    r=one(h,'edge'); reps.append({'iteration':i+1,'pass':r['pass'],'best':r['best']})
   except Exception as e: reps.append({'iteration':i+1,'exception':repr(e),'pass':False})
  out['edge_repeated']={'iterations':reps,'pass':all(r.get('pass') for r in reps)}
 OUT.write_text(json.dumps(out,indent=2))
 print(json.dumps({k:v.get('pass') for k,v in out.items()},indent=2))
if __name__=='__main__': main()
