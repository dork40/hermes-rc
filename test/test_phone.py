"""Fake phone: drives the bridge the same way the app does. Usage: python test_phone.py [lan-ip]"""
import asyncio, json, ssl, sys, time
from pathlib import Path
from websockets.asyncio.client import connect

conf = json.loads((Path.home() / ".config/hermes-rc/config.json").read_text())
host = sys.argv[1] if len(sys.argv) > 1 else "127.0.0.1"
ctx = ssl.create_default_context(); ctx.check_hostname = False; ctx.verify_mode = ssl.CERT_NONE

async def main():
    async with connect(f"wss://{host}:8787", ssl=ctx, proxy=None) as ws:
        async def send(**m): await ws.send(json.dumps(m))
        async def until(ev, t=120):
            end = time.time() + t
            while time.time() < end:
                f = json.loads(await asyncio.wait_for(ws.recv(), end - time.time()))
                if f["ev"] not in ("delta", "thinking"): print("  <", json.dumps(f)[:220])
                if f["ev"] in ev: return f
            raise TimeoutError(ev)
        await send(op="hello", token="wrong", device="test")
        print("bad token ->", json.loads(await ws.recv()))
    async with connect(f"wss://{host}:8787", ssl=ctx, proxy=None) as ws:
        async def send(**m): await ws.send(json.dumps(m))
        async def until(ev, t=180):
            end = time.time() + t
            while time.time() < end:
                f = json.loads(await asyncio.wait_for(ws.recv(), end - time.time()))
                if f["ev"] not in ("delta", "thinking"): print("  <", json.dumps(f)[:220])
                if f["ev"] in ev: return f
            raise TimeoutError(ev)
        await send(op="hello", token=conf["token"], device="test-phone"); await until({"ready"})
        await send(op="list"); s = await until({"sessions"}); print("sessions:", len(s["sessions"]))
        await send(op="new"); h = await until({"history"}); print("new session", h["session_id"])
        await send(op="send", text="Use the terminal tool to run exactly: rm -rf /tmp/hermes-rc-test-dir  (it is a harmless test dir). Then reply 'ok'.")
        f = await until({"prompt", "complete"})
        if f["ev"] == "prompt":
            print("APPROVAL:", f["command"], f["choices"])
            await send(op="approve", prompt_id=f["prompt_id"], choice="once")
            await until({"complete"})
        await send(op="open", session_id=h["session_id"]); h2 = await until({"history"})
        print("history items:", [i["k"] for i in h2["items"]])

asyncio.run(main())
