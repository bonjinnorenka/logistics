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
    "central_sink_pipe": (OVERWORLD, 2003, -60, 1),
    "central_sink_chest": (OVERWORLD, 2004, -60, 1),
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
    "central_sink_pipe", "central_sink_chest", "edge", "edge_pipe", "requester",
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
                return self._recv()[1]
            except (OSError, RuntimeError):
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
    start = reply.find("{")
    if start < 0: raise ValueError("no SNBT object in reply: " + reply[:120])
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
        return parse_data_get(reply)

    def audit(self, names=None):
        totals = Counter()
        detail = {}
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

    def forceload(self, on=True):
        verb = "add" if on else "remove"
        self.dim_cmd(OVERWORLD, f"forceload {verb} 2000 0 2004 2")
        self.dim_cmd(NETHER, f"forceload {verb} 2000 0 2004 2")

    def clear_rig(self):
        self.forceload(True)
        self.dim_cmd(OVERWORLD, "fill 1996 -61 -4 2008 -56 6 minecraft:air")
        self.dim_cmd(NETHER, "fill 1996 62 -4 2008 68 6 minecraft:air")
        self.dim_cmd(OVERWORLD, "fill 1996 -61 -4 2008 -61 6 minecraft:stone")
        self.dim_cmd(NETHER, "fill 1996 63 -4 2008 63 6 minecraft:stone")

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
        self.energy("central_power")
        self.energy("edge_power")
        self.cmd(f'logistics gateway pair "{OVERWORLD}" 2003 -60 0 {pair}')
        self.dim_cmd(NETHER, f'logistics gateway pair "{NETHER}" 2003 64 0 {pair}')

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
        nbt = f'{{LogisticsData:{{ModuleState:{{"{key}":{{supplies:{{"{slot}":{{item:"{item}",amount:{amount}}}}}}}}}}}}}'
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def build_branch_modules(self):
        def setb(name, block):
            dim,x,y,z=C[name]; self.dim_cmd(dim, f"setblock {x} {y} {z} {block}")
        setb("supplier_pipe", "logistics:pipe/chassis_logistics_pipe_mk1")
        setb("supplier_chest", "minecraft:chest")
        setb("extractor_pipe", "logistics:pipe/chassis_logistics_pipe_mk1")
        setb("extractor_chest", "minecraft:chest")
        self.install_module("supplier_pipe", "logistics:pipe/active_supplier_module", "11111111-1111-1111-1111-111111111111")
        self.install_module("extractor_pipe", "logistics:pipe/extractor_module_mkiii", "22222222-2222-2222-2222-222222222222")

    def build_central_processing(self):
        def setb(name, block):
            dim,x,y,z=C[name]; self.dim_cmd(dim, f"setblock {x} {y} {z} {block}")
        setb("crafting_pipe", "logistics:pipe/crafting_logistics_pipe")
        setb("crafter", "minecraft:crafter")
        setb("central_sink_pipe", "logistics:pipe/chassis_logistics_pipe_mk1")
        setb("central_sink_chest", "minecraft:chest")
        self.install_module("central_sink_pipe", "logistics:pipe/item_sink_module", "33333333-3333-3333-3333-333333333333")

    def configure_crafter(self, ingredient, result, result_count=4):
        dim,x,y,z=C["crafting_pipe"]
        nbt = ('{LogisticsData:{ModuleState:{craftingmodule:{'
               f'recipe_items:{{"0":"{ingredient}"}},recipe_counts:{{"0":1}},'
               f'result_item:"{result}",result_count:{result_count}}}}}}}')
        self.dim_cmd(dim, f"data merge block {x} {y} {z} {nbt}")

    def stop(self):
        subprocess.run(["bash", "stop.sh"], cwd=self.server_dir, check=False,
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=20)
        end=time.time()+30
        while time.time()<end:
            try:
                socket.create_connection(("127.0.0.1", self.rcon.port), timeout=0.3).close()
                time.sleep(0.5)
            except OSError:
                return
        raise TimeoutError("server did not stop")

    def start(self):
        out = open(self.server_dir / "logs" / "harness-stdout.log", "ab", buffering=0)
        subprocess.Popen(["bash", "start.sh"], cwd=self.server_dir, stdout=out,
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
