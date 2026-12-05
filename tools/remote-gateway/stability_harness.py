#!/usr/bin/env python3
"""Reusable Remote Gateway stability-test harness for a dedicated NeoForge server.

The harness intentionally uses only server commands/RCON and block-entity data. It does not
call gateway internals, so a passing scenario exercises the normal Requester/Supplier/Extractor
logistics path. Coordinates and pair ids default to an isolated far-away test rig in rc1-test.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import socket
import struct
import subprocess
import sys
import time
from collections import Counter
from pathlib import Path

OVERWORLD = "minecraft:overworld"
NETHER = "minecraft:the_nether"

# Isolated rig: centre in the overworld, branch in the nether. Both chunks are force-loaded
# only while a scenario needs them to run; chunk tests explicitly remove the forceload tickets.
C = {
    "central_chest": (OVERWORLD, 2000, -60, 0),
    "central_provider": (OVERWORLD, 2001, -60, 0),
    "central_pipe": (OVERWORLD, 2002, -60, 0),
    "hub": (OVERWORLD, 2003, -60, 0),
    "central_power": (OVERWORLD, 2001, -59, 0),
    "crafting_pipe": (OVERWORLD, 2002, -60, 1),
    "crafter": (OVERWORLD, 2002, -60, 2),
    "crafting_pipe2": (OVERWORLD, 2001, -60, 1),
    "crafter2": (OVERWORLD, 2001, -60, 2),
    "central_sink_pipe": (OVERWORLD, 2002, -60, -1),
    "central_sink_chest": (OVERWORLD, 2002, -60, -2),
    "edge": (NETHER, 2003, 64, 0),
    "edge_pipe": (NETHER, 2002, 64, 0),
    "edge_power": (NETHER, 2002, 65, 0),
    "requester": (NETHER, 2001, 64, 0),
    "requester_chest": (NETHER, 2000, 64, 0),
    "supplier_pipe": (NETHER, 2002, 64, 1),
    "supplier_chest": (NETHER, 2002, 64, 2),
    "extractor_pipe": (NETHER, 2001, 64, 1),
    "extractor_chest": (NETHER, 2001, 64, 2),
}
AUDIT_BLOCKS = [
    "central_chest", "central_provider", "central_pipe", "hub", "crafting_pipe", "crafter",
    "central_sink_pipe", "central_sink_chest", "crafting_pipe2", "crafter2", "edge", "edge_pipe", "requester",
    "requester_chest", "supplier_pipe", "supplier_chest", "extractor_pipe", "extractor_chest",
]
TRACKED_ITEMS = [
    "minecraft:diamond", "minecraft:iron_ingot", "minecraft:oak_log", "minecraft:oak_planks",
    "minecraft:crafting_table", "minecraft:cobblestone", "minecraft:stone", "minecraft:chest",
]


class Rcon:
    def __init__(self, host="127.0.0.1", port=25575, password="rc1-test", timeout=8):
        self.host, self.port, self.password, self.timeout = host, port, password, timeout
        self.sock = None
        self.req = 0

    def __enter__(self):
        self.connect()
        return self

    def __exit__(self, *exc):
        self.close()

    def connect(self):
        self.close()
        self.sock = socket.create_connection((self.host, self.port), timeout=self.timeout)
        self.req = 0
        self._send(3, self.password)
        req, _ = self._recv()
        if req == -1:
            raise RuntimeError("RCON authentication failed")

    def close(self):
        if self.sock is not None:
            try: self.sock.close()
            except OSError: pass
        self.sock = None

    def _send(self, kind, body):
        self.req += 1
        payload = struct.pack("<ii", self.req, kind) + body.encode() + b"\0\0"
        self.sock.sendall(struct.pack("<i", len(payload)) + payload)

    def _read(self, n):
        out = b""
        while len(out) < n:
            part = self.sock.recv(n - len(out))
            if not part: raise RuntimeError("RCON connection closed")
            out += part
        return out

    def _recv(self):
        (length,) = struct.unpack("<i", self._read(4))
        data = self._read(length)
        req, _kind = struct.unpack("<ii", data[:8])
        return req, data[8:-2].decode("utf8", "replace")

    def cmd(self, command):
        for attempt in range(3):
            try:
                if self.sock is None: self.connect()
                self._send(2, command)
                expected=self.req
                # RCON responses can arrive after a subsequent command when the server is busy.
                # Match the request id instead of treating the next unrelated packet as ours.
                while True:
                    req, body = self._recv()
                    if req == expected:
                        return body
            except (OSError, RuntimeError):
                self.close()
                if attempt == 2: raise
                time.sleep(0.2)


# Small SNBT parser sufficient for block-entity output returned by `data get block`.
class SnbtParser:
    def __init__(self, text):
        self.text, self.i = text, 0

    def parse(self):
        value = self.value()
        self.ws()
        return value

    def ws(self):
        while self.i < len(self.text) and self.text[self.i].isspace(): self.i += 1

    def value(self):
        self.ws()
        if self.i >= len(self.text): raise ValueError("unexpected end")
        ch = self.text[self.i]
        if ch == "{": return self.obj()
        if ch == "[": return self.arr()
        if ch == '"': return self.string()
        return self.atom()

    def obj(self):
        self.i += 1
        out = {}
        while True:
            self.ws()
            if self.i < len(self.text) and self.text[self.i] == "}":
                self.i += 1
                return out
            key = self.string() if self.text[self.i] == '"' else self.bare()
            self.ws()
            if self.text[self.i] != ":": raise ValueError("expected ':' at " + str(self.i))
            self.i += 1
            out[key] = self.value()
            self.ws()
            if self.i < len(self.text) and self.text[self.i] == ",": self.i += 1

    def arr(self):
        self.i += 1
        # Typed arrays ([I;1,2]) are represented as plain lists here.
        if self.i < len(self.text) and self.text[self.i] in "BIL":
            self.i += 1
            if self.i < len(self.text) and self.text[self.i] == ";": self.i += 1
        out = []
        while True:
            self.ws()
            if self.i < len(self.text) and self.text[self.i] == "]":
                self.i += 1
                return out
            out.append(self.value())
            self.ws()
            if self.i < len(self.text) and self.text[self.i] == ",": self.i += 1

    def string(self):
        self.i += 1
        out = []
        while self.i < len(self.text):
            ch = self.text[self.i]
            self.i += 1
            if ch == '"': return "".join(out)
            if ch == "\\" and self.i < len(self.text):
                ch = self.text[self.i]
                self.i += 1
            out.append(ch)
        raise ValueError("unterminated string")

    def bare(self):
        start = self.i
        while self.i < len(self.text) and self.text[self.i] not in ":,]} \t\r\n": self.i += 1
        return self.text[start:self.i]

    def atom(self):
        raw = self.bare()
        if raw in ("true", "false"): return raw == "true"
        m = re.fullmatch(r"([+-]?\d+)([bBsSlL]?)", raw)
        if m: return int(m.group(1))
        m = re.fullmatch(r"([+-]?(?:\d+\.\d*|\d*\.\d+|\d+)(?:[eE][+-]?\d+)?)([fFdD]?)", raw)
        if m: return float(m.group(1))
        return raw


def parse_data_get(reply):
    starts=[i for i in (reply.find("{"),reply.find("[")) if i>=0]
    if not starts: raise ValueError("no SNBT value in reply: " + reply[:120])
    start=min(starts)
    return SnbtParser(reply[start:]).parse()


def item_count(obj, counts):
    if isinstance(obj, dict) and isinstance(obj.get("id"), str) and isinstance(obj.get("count"), int):
        counts[obj["id"]] += obj["count"]


def physical_items(block_data):
    """Count physical item copies in known storage fields; never order/reservation metadata."""
    counts = Counter()
    for entry in block_data.get("Items", []) or []: item_count(entry, counts)
    ld = block_data.get("LogisticsData", {}) or {}

    # Vanilla inventories exposed by machines not under Items are outside this harness's rig.
    for entry in ld.get("ItemsInTransit", []) or []:
        if isinstance(entry, dict): item_count(entry.get("item"), counts)

    # Gateway public received inventory and forward stock are direct ItemStack lists.
    for key in ("received", "forwardStock"):
        for entry in ld.get(key, []) or []: item_count(entry, counts)

    # Gateway transfer buffers physically hold their stack payload.
    buffer_entries = ((ld.get("buffer") or {}).get("entries")) or []
    for entry in buffer_entries:
        if isinstance(entry, dict): item_count(entry.get("stack"), counts)

    # Edge outbound send queue entries physically belong to the edge until the hub accepts them.
    send_entries = ((ld.get("send") or {}).get("entries")) or []
    for entry in send_entries:
        if isinstance(entry, dict): item_count(entry.get("stack"), counts)

    # Hub order and deposit slots wrap ItemStack in an Item child.
    for store in ("orderStock", "deposit"):
        slots = ((ld.get(store) or {}).get("slots")) or []
        for entry in slots:
            if isinstance(entry, dict): item_count(entry.get("Item"), counts)
    return counts


class Harness:
    def __init__(self, server_dir, host="127.0.0.1", port=25575, password="rc1-test"):
        self.server_dir = Path(server_dir)
        self.rcon = Rcon(host, port, password)
        self.log_path = self.server_dir / "logs" / "latest.log"

    def cmd(self, command):
        return self.rcon.cmd(command)

    def dim_cmd(self, dim, command):
        return self.cmd(f"execute in {dim} run {command}")

    def data(self, pos):
        dim, x, y, z = pos
        reply = self.dim_cmd(dim, f"data get block {x} {y} {z}")
        if "has the following block data" not in reply:
            raise RuntimeError(f"cannot read block {pos}: {reply}")
        try:
            return parse_data_get(reply)
        except (IndexError, ValueError):
            # Large gateway order books can exceed the 4096-byte RCON response cap. Physical
            # audits do not need that metadata, so re-read only the physical storage paths.
            return self.data_physical(pos)


    def _data_path(self, dim, x, y, z, path):
        reply=self.dim_cmd(dim, f"data get block {x} {y} {z} {path}")
        if "has the following block data" not in reply:
            return None
        return parse_data_get(reply)

    def data_physical(self, pos):
        """Read only physical-storage paths, avoiding huge order-book NBT that RCON truncates."""
        dim,x,y,z=pos
        out={"LogisticsData":{}}
        items=self._data_path(dim,x,y,z,"Items")
        if isinstance(items,list): out["Items"]=items
        paths={
            "LogisticsData.ItemsInTransit":("ItemsInTransit",),
            "LogisticsData.received":("received",),
            "LogisticsData.forwardStock":("forwardStock",),
            "LogisticsData.buffer":("buffer",),
            "LogisticsData.send":("send",),
            "LogisticsData.orderStock":("orderStock",),
            "LogisticsData.deposit":("deposit",),
        }
        for path,(key,) in paths.items():
            value=self._data_path(dim,x,y,z,path)
            if value is not None: out["LogisticsData"][key]=value
        return out

    def audit(self, names=None):
        """Read every physical inventory while ticks are frozen.

        Each RCON block read is atomic by itself, but the world keeps moving between reads. Without
        a freeze a stack leaving one inventory and entering another can be counted twice or missed
        for reasons that have nothing to do with logistics correctness.
        """
        totals = Counter()
        detail = {}
        self.cmd('tick freeze')
        try:
            for name in names or AUDIT_BLOCKS:
                pos = C[name]
                try:
                    data = self.data(pos)
                    counts = physical_items(data)
                except Exception as exc:
                    counts = Counter()
                    detail[name] = {"error": str(exc)}
                    continue
                detail[name] = dict(sorted(counts.items()))
                totals.update(counts)
        finally:
            self.cmd('tick unfreeze')
        return {"totals": dict(sorted(totals.items())), "blocks": detail}

    def wait_true(self, predicate, timeout=20, interval=0.2, label="condition"):
        end = time.time() + timeout
        last = None
        while time.time() < end:
            try:
                last = predicate()
                if last: return last
            except Exception as exc:
                last = exc
            time.sleep(interval)
        raise TimeoutError(f"timed out waiting for {label}; last={last}")

    def wait_count(self, block, item, amount, timeout=20):
        def ready():
            counts = physical_items(self.data(C[block]))
            return counts.get(item, 0) >= amount
        return self.wait_true(ready, timeout=timeout, label=f"{amount}x {item} in {block}")

    def _bounds(self, dim):
        pts=[p for p in C.values() if p[0]==dim]
        return min(p[1] for p in pts),max(p[1] for p in pts),min(p[3] for p in pts),max(p[3] for p in pts)

    def forceload(self, on=True):
        verb = "add" if on else "remove"
        for dim in (OVERWORLD, NETHER):
            x1,x2,z1,z2=self._bounds(dim)
            self.dim_cmd(dim, f"forceload {verb} {x1} {z1} {x2} {z2}")

    def clear_rig(self):
        self.forceload(True)
        for dim,yfloor,y1,y2 in ((OVERWORLD,-61,-61,-56),(NETHER,63,62,68)):
            x1,x2,z1,z2=self._bounds(dim)
            x1,x2,z1,z2=x1-4,x2+4,z1-4,z2+4
            self.dim_cmd(dim, f"fill {x1} {y1} {z1} {x2} {y2} {z2} minecraft:air")
            # Remove drops produced when the previous rig's inventories were replaced. These are
            # pre-test cleanup, not part of the measured ledger.
            self.dim_cmd(dim, f"kill @e[type=minecraft:item,x={x1},y={y1},z={z1},dx={x2-x1},dy={y2-y1},dz={z2-z1}]")
            self.dim_cmd(dim, f"fill {x1} {yfloor} {z1} {x2} {yfloor} {z2} minecraft:stone")

    def build_core_rig(self, pair="rc7-main"):
        self.clear_rig()
        def setb(name, block):
            dim,x,y,z=C[name]; self.dim_cmd(dim, f"setblock {x} {y} {z} {block}")
        setb("central_chest", "minecraft:chest")
        setb("central_provider", "logistics:pipe/provider_logistics_pipe")
        setb("central_pipe", "logistics:pipe/basic_logistics_pipe")
        setb("hub", "logistics:pipe/hub_gateway")
        setb("central_power", "logistics:pipe/power_junction")
        setb("edge", "logistics:pipe/edge_gateway")
        setb("edge_pipe", "logistics:pipe/basic_logistics_pipe")
        setb("edge_power", "logistics:pipe/power_junction")
        setb("requester", "logistics:pipe/requester_logistics_pipe")
        setb("requester_chest", "minecraft:chest")
        self.kill_drops()
        self.energy("central_power")
        self.energy("edge_power")
        self.cmd(f'logistics gateway pair "{OVERWORLD}" {C["hub"][1]} {C["hub"][2]} {C["hub"][3]} {pair}')
        self.dim_cmd(NETHER, f'logistics gateway pair "{NETHER}" {C["edge"][1]} {C["edge"][2]} {C["edge"][3]} {pair}')

    def kill_drops(self):
        for dim,y1,y2 in ((OVERWORLD,-61,-50),(NETHER,62,70)):
            x1,x2,z1,z2=self._bounds(dim)
            x1,x2,z1,z2=x1-4,x2+4,z1-4,z2+4
            self.dim_cmd(dim, f"kill @e[type=minecraft:item,x={x1},y={y1},z={z1},dx={x2-x1},dy={y2-y1},dz={z2-z1}]")

    def energy(self, name, amount=1000000):
        dim,x,y,z=C[name]
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {{LogisticsData:{{components:{{energy:{{amount:{amount}L}}}}}}}}")

    def fill(self, name, slot_items):
        dim,x,y,z=C[name]
        for slot,(item,count) in enumerate(slot_items):
            self.dim_cmd(dim, f"item replace block {x} {y} {z} container.{slot} with {item} {count}")

    def configure_requester(self, item, amount, slot=0):
        dim,x,y,z=C["requester"]
        nbt = f'{{LogisticsData:{{ModuleState:{{requestermodule:{{requests:{{"{slot}":{{item:"{item}",amount:{amount}}}}}}}}}}}}}'
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def clear_requester(self):
        dim,x,y,z=C["requester"]
        self.dim_cmd(dim, f"data remove block {x} {y} {z} LogisticsData.ModuleState.requestermodule.requests")

    def install_module(self, block, module_item, module_uuid, slot=0):
        dim,x,y,z=C[block]
        nbt = ('{LogisticsData:{ModuleState:{chassispipe:{"%d":{count:1,id:"%s",'
               'components:{"minecraft:custom_data":{logistics_module_id:"%s"}}}}}}}') % (slot,module_item,module_uuid)
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def configure_supplier(self, item, amount, slot=0, module_uuid="11111111-1111-1111-1111-111111111111"):
        dim,x,y,z=C["supplier_pipe"]
        key=f"module.{module_uuid}.suppliermodule"
        nbt = f'{{LogisticsData:{{ModuleState:{{"{key}":{{supplier_direction:"3",supplies:{{"{slot}":{{item:"{item}",amount:{amount}}}}}}}}}}}}}'
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def build_branch_modules(self, install_extractor=True):
        def setb(name, block):
            dim,x,y,z=C[name]; self.dim_cmd(dim, f"setblock {x} {y} {z} {block}")
        setb("supplier_pipe", "logistics:pipe/chassis_logistics_pipe_mk1")
        setb("supplier_chest", "minecraft:chest")
        setb("extractor_pipe", "logistics:pipe/chassis_logistics_pipe_mk1")
        setb("extractor_chest", "minecraft:chest")
        self.install_module("supplier_pipe", "logistics:pipe/active_supplier_module", "11111111-1111-1111-1111-111111111111")
        if install_extractor:
            self.install_module("extractor_pipe", "logistics:pipe/extractor_module_mkiii", "22222222-2222-2222-2222-222222222222")

    def build_central_processing(self):
        def setb(name, block):
            dim,x,y,z=C[name]; self.dim_cmd(dim, f"setblock {x} {y} {z} {block}")
        setb("crafting_pipe", "logistics:pipe/crafting_logistics_pipe")
        setb("crafter", "minecraft:crafter")
        setb("crafting_pipe2", "logistics:pipe/crafting_logistics_pipe")
        setb("crafter2", "minecraft:crafter")
        setb("central_sink_pipe", "logistics:pipe/chassis_logistics_pipe_mk1")
        setb("central_sink_chest", "minecraft:chest")
        self.install_module("central_sink_pipe", "logistics:pipe/item_sink_module", "33333333-3333-3333-3333-333333333333")

    def configure_crafter(self, ingredient, result, result_count=4, block="crafting_pipe"):
        dim,x,y,z=C[block]
        nbt = ('{LogisticsData:{ModuleState:{craftingmodule:{'
               'recipe_items:{"0":"%s"},recipe_counts:{"0":1},'
               'result_item:"%s",result_count:%d}'
               '}}}') % (ingredient, result, result_count)
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def configure_extractor_direction(self, direction_index=3, module_uuid="22222222-2222-2222-2222-222222222222"):
        dim,x,y,z=C["extractor_pipe"]
        key=f"module.{module_uuid}.advancedextractormodule"
        nbt=f'{{LogisticsData:{{ModuleState:{{"{key}":{{extract_direction:"{direction_index}"}}}}}}}}'
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def power_extractor(self):
        dim,x,y,z=C["extractor_pipe"]
        # A real creative engine beside the standalone extractor pipe. The engine faces east into
        # the pipe and is driven by a redstone block, so extraction uses the normal power path.
        self.dim_cmd(dim, f"setblock {x-1} {y} {z} logistics:power/creative_engine[facing=east]")
        self.dim_cmd(dim, f"setblock {x-2} {y} {z} minecraft:redstone_block")

    def configure_sink_default(self, enabled=True, module_uuid="33333333-3333-3333-3333-333333333333"):
        dim,x,y,z=C["central_sink_pipe"]
        key=f"module.{module_uuid}.sinkmodule"
        nbt=f'{{LogisticsData:{{ModuleState:{{"{key}":{{default_route:{1 if enabled else 0}}}}}}}}}'
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def configure_crafter_grid(self, ingredients, result, result_count=1, block="crafting_pipe"):
        dim,x,y,z=C[block]
        items=[]; counts=[]
        for slot,(item,count) in ingredients.items():
            items.append(f'"{slot}":"{item}"')
            counts.append(f'"{slot}":{count}')
        nbt=('{LogisticsData:{ModuleState:{craftingmodule:{'
             'recipe_items:{%s},recipe_counts:{%s},result_item:"%s",result_count:%d}'
             '}}}') % (','.join(items),','.join(counts),result,result_count)
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def stop(self):
        # A persistent RCON client can keep the vanilla shutdown path alive: the server joins
        # each client thread while that client may still be waiting for the server thread to
        # finish a command. Close our control channel before requesting the actual process stop.
        self.rcon.close()
        port_pids=set()
        try:
            import re
            out=subprocess.run(["ss","-ltnp"],capture_output=True,text=True,timeout=2).stdout
            for line in out.splitlines():
                if f":{self.rcon.port}" in line or ":25565" in line:
                    port_pids.update(int(m) for m in re.findall(r"pid=(\d+)", line))
        except Exception:
            port_pids=set()
        subprocess.run(["bash", "stop.sh"], cwd=self.server_dir, check=False,
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=20)
        end=time.time()+30
        while time.time()<end:
            try:
                socket.create_connection(("127.0.0.1", self.rcon.port), timeout=0.3).close()
                time.sleep(0.5)
            except OSError:
                break
        else:
            raise TimeoutError("server RCON port did not close")
        # The port closing is necessary but not sufficient. Ensure the original JVM really
        # exited before starting another one against the same world.
        # Large accumulated test worlds make the final save-then-exit crawl: the JVM can keep
        # writing chunk data for well over the original 20s after the RCON listener is gone.
        # An unreaped zombie still answers os.kill(pid, 0): detect it via /proc state.
        def alive_real(pid):
            try:
                st=open(f"/proc/{pid}/stat").read().split()
                return st[2]!='Z'
            except OSError:
                return False
        end=time.time()+150
        dumped=False
        while time.time()<end:
            proc=getattr(self,'proc',None)
            if proc is not None and proc.poll() is not None and not port_pids:
                return
            alive=[]
            for pid in port_pids:
                if alive_real(pid): alive.append(pid)
            if not alive:
                if proc is not None:
                    try: proc.wait(timeout=0)
                    except Exception: pass
                return
            if not dumped and time.time()>end-90:
                dumped=True
                try:
                    for pid in alive:
                        threads={}
                        import glob
                        for t in glob.glob(f"/proc/{pid}/task/*/comm"):
                            name=open(t).read().strip()
                            threads[name]=threads.get(name,0)+1
                        print("slow-exit thread inventory pid",pid,sorted(threads.items()),flush=True)
                except Exception as e:
                    print("thread inventory failed:",e,flush=True)
            time.sleep(.5)
        raise TimeoutError("server process did not exit: "+repr(sorted(alive)))

    def start(self):
        out = open(self.server_dir / "logs" / "harness-stdout.log", "ab", buffering=0)
        self.proc=subprocess.Popen(["bash", "start.sh"], cwd=self.server_dir, stdout=out,
                         stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                         start_new_session=True, close_fds=True)
        end=time.time()+45
        while time.time()<end:
            try:
                self.rcon.connect()
                reply=self.rcon.cmd("list")
                if "players online" in reply: return
            except Exception:
                time.sleep(0.7)
        raise TimeoutError("server did not start")

    def restart(self):
        self.stop()
        self.start()
        self.forceload(True)


def main():
    ap=argparse.ArgumentParser()
    ap.add_argument("--server", default="/home/ryokuryu/exp/work/rc1-acceptance/server")
    ap.add_argument("action", choices=["build","audit","clear","restart-check","ping"])
    ap.add_argument("--json", action="store_true")
    args=ap.parse_args()
    h=Harness(args.server)
    with h.rcon:
        if args.action=="ping":
            print(h.cmd("list"))
        elif args.action=="build":
            h.build_core_rig()
            print("built")
        elif args.action=="clear":
            h.clear_rig(); print("cleared")
        elif args.action=="audit":
            print(json.dumps(h.audit(), indent=2, ensure_ascii=False))
        elif args.action=="restart-check":
            h.restart(); print("restarted")

if __name__=="__main__":
    main()
