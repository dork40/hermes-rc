import asyncio, json, ssl, base64, time
from pathlib import Path
from websockets.asyncio.client import connect
conf = json.loads((Path.home()/".config/hermes-rc/config.json").read_text())
ctx = ssl.create_default_context(); ctx.check_hostname=False; ctx.verify_mode=ssl.CERT_NONE
async def main():
    async with connect("wss://127.0.0.1:8787", ssl=ctx, proxy=None, max_size=None) as ws:
        async def send(**m): await ws.send(json.dumps(m))
        async def until(ev, t=150):
            end=time.time()+t
            while True:
                f=json.loads(await asyncio.wait_for(ws.recv(), end-time.time()))
                if f["ev"] not in ("delta","thinking","upload_progress"): print(" <", json.dumps(f)[:200])
                if f["ev"] in ev: return f
        await send(op="hello", token=conf["token"], device="test"); await until({"ready"})
        await send(op="new"); await until({"history"})
        data = Path("/tmp/rc-red.png").read_bytes()
        await send(op="upload_begin", id="u1", name="red square.png", mime="image/png", size=len(data))
        await send(op="upload_chunk", id="u1", data=base64.b64encode(data).decode()); await until({"upload_progress"})
        await send(op="upload_end", id="u1"); await until({"uploaded"})
        await send(op="send", text="What color is the attached image? One word.", files=["u1"])
        await until({"complete"})
asyncio.run(main())
