#!/usr/bin/env python3
"""
Сервер-ретранслятор для AirDrop (передача между разными сетями/странами, в т.ч. по мобильному интернету).

Запуск на сервере с публичным IP/доменом:   python3 relay.py [порт]      (по умолчанию 47480)
В приложении: Настройки -> «Сервер-ретранслятор» -> host:47480

Принцип: получатель создаёт «комнату» (код из 8 символов), отправитель входит по коду, сервер пересылает
байты между ними. Данные зашифрованы между самими устройствами (ECDH + AES-GCM), сервер видит только шифртекст.
Комната одноразовая и живёт до 10 минут. Нужен только Python 3.8+, сторонних библиотек нет.
"""
import asyncio
import re
import sys
import time

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 47480
WAIT_SECONDS = 600           # сколько комната ждёт отправителя
MAX_SESSION_SECONDS = 6 * 3600
MAX_ROOMS = 1000
MAX_FAILS = 20               # неудачных попыток входа с одного IP за окно
FAIL_WINDOW = 600
CODE_RE = re.compile(r"[A-Z2-9]{8}")

rooms = {}   # code -> {"ev": Event, "peer": (reader, writer) | None, "done": Future}
fails = {}   # ip -> [timestamps]


def too_many_fails(ip):
    now = time.time()
    lst = [t for t in fails.get(ip, []) if now - t < FAIL_WINDOW]
    fails[ip] = lst
    return len(lst) >= MAX_FAILS


async def reply(w, text):
    try:
        w.write((text + "\n").encode())
        await w.drain()
    except Exception:
        pass


async def pipe(r, w):
    try:
        while True:
            data = await r.read(65536)
            if not data:
                break
            w.write(data)
            await w.drain()
    except Exception:
        pass
    finally:
        try:
            w.close()
        except Exception:
            pass


async def handle(r, w):
    ip = (w.get_extra_info("peername") or ("?",))[0]
    try:
        line = await asyncio.wait_for(r.readline(), 10)
        parts = line.decode("ascii", "ignore").split()
        if len(parts) != 3 or parts[0] != "ADRELAY1" or parts[1] not in ("C", "J") or not CODE_RE.fullmatch(parts[2]):
            await reply(w, "ERR bad")
            return
        _, role, code = parts

        if role == "C":
            if code in rooms or len(rooms) >= MAX_ROOMS:
                await reply(w, "ERR busy")
                return
            room = {"ev": asyncio.Event(), "peer": None, "done": asyncio.get_event_loop().create_future()}
            rooms[code] = room
            await reply(w, "WAIT")
            try:
                await asyncio.wait_for(room["ev"].wait(), WAIT_SECONDS)
            except asyncio.TimeoutError:
                rooms.pop(code, None)
                await reply(w, "ERR timeout")
                return
            pr, pw = room["peer"]
            await reply(w, "READY")
            await reply(pw, "READY")
            try:
                await asyncio.wait_for(
                    asyncio.gather(pipe(r, pw), pipe(pr, w)), MAX_SESSION_SECONDS)
            except asyncio.TimeoutError:
                pass
            finally:
                for x in (w, pw):
                    try:
                        x.close()
                    except Exception:
                        pass
                if not room["done"].done():
                    room["done"].set_result(True)
        else:
            if too_many_fails(ip):
                await reply(w, "ERR blocked")
                return
            room = rooms.pop(code, None)   # одноразовая комната
            if room is None:
                fails.setdefault(ip, []).append(time.time())
                await reply(w, "ERR nocode")
                return
            room["peer"] = (r, w)
            room["ev"].set()
            await room["done"]             # соединение живёт, пока работает обмен
    except Exception:
        pass
    finally:
        try:
            w.close()
        except Exception:
            pass


async def main():
    server = await asyncio.start_server(handle, "0.0.0.0", PORT)
    print(f"AirDrop relay listening on :{PORT}", flush=True)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main())
