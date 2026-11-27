"""Fake phone: checks the recent-sessions list. Usage: python test_recent.py"""
import asyncio, json, ssl
from pathlib import Path
from websockets.asyncio.client import connect
conf = json.loads((Path.home() / ".config/hermes-rc/config.json").read_text())
ctx = ssl.create_default_context(); ctx.check_hostname = False; ctx.verify_mode = ssl.CERT_NONE
async def main():
    async with connect("wss://127.0.0.1:8787", ssl=ctx, proxy=None) as ws:
        await ws.send(json.dumps({"op": "hello", "token": conf["token"], "device": "test"}))
        print(json.loads(await ws.recv())["ev"])
        await ws.send(json.dumps({"op": "recent"}))
        while True:
            f = json.loads(await asyncio.wait_for(ws.recv(), 30))
            if f["ev"] in ("recent", "error"):
                rows = f.get("sessions", [])
                print(f["ev"], len(rows), [r["title"][:30] for r in rows[:5]], f.get("text", ""))
                if rows:  # open the newest one to prove it resumes
                    await ws.send(json.dumps({"op": "open", "session_id": rows[0]["id"]}))
                    while True:
                        g = json.loads(await asyncio.wait_for(ws.recv(), 60))
                        if g["ev"] in ("history", "error"):
                            print(g["ev"], g.get("title"), len(g.get("items", [])), g.get("text", "")); return
                return
asyncio.run(main())
