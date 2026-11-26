"""Create a fresh session through the bridge and print its id."""
import asyncio, json, ssl
from pathlib import Path
from websockets.asyncio.client import connect

conf = json.loads((Path.home() / ".config/hermes-rc/config.json").read_text())
ctx = ssl.create_default_context(); ctx.check_hostname = False; ctx.verify_mode = ssl.CERT_NONE

async def main():
    async with connect("wss://127.0.0.1:8787", ssl=ctx, proxy=None, max_size=None) as ws:
        await ws.send(json.dumps({"op": "hello", "token": conf["token"], "device": "t"})); await ws.recv()
        await ws.send(json.dumps({"op": "new"}))
        while True:
            f = json.loads(await ws.recv())
            if f["ev"] == "history":
                print(f["session_id"]); return

asyncio.run(main())
