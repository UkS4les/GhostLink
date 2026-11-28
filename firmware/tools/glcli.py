#!/usr/bin/env python3
"""Cliente de teste do firmware GhostLink pela serial.

Uso:   python3 glcli.py [/dev/ttyUSB0]
Exemplos de comando no prompt:
    info
    wifi_scan
    wifi_sniff ch=6 secs=20
    ble_scan secs=15
    ir_listen secs=30
    ir_send proto=NEC value=20DF10EF
    ir_send raw=[9000,4500,560,560] khz=38
    stop
"""
import json
import sys
import threading

import serial  # pip install pyserial


def parse_args(tokens):
    args = {}
    for token in tokens:
        key, _, value = token.partition("=")
        try:
            args[key] = json.loads(value)
        except json.JSONDecodeError:
            args[key] = value
    return args


def reader(port):
    for raw in port:
        line = raw.decode(errors="replace").strip()
        if not line:
            continue
        try:
            print(json.dumps(json.loads(line), ensure_ascii=False))
        except json.JSONDecodeError:
            print(f"  {line}")  # log de boot do ESP32 etc.


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else "/dev/ttyUSB0"
    port = serial.Serial(path, 115200)
    threading.Thread(target=reader, args=(port,), daemon=True).start()

    msg_id = 0
    try:
        while True:
            parts = input().split()
            if not parts:
                continue
            msg_id += 1
            msg = {"id": msg_id, "cmd": parts[0]}
            args = parse_args(parts[1:])
            if args:
                msg["args"] = args
            port.write((json.dumps(msg) + "\n").encode())
    except (EOFError, KeyboardInterrupt):
        pass


if __name__ == "__main__":
    main()
