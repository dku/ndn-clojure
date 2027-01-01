#!/usr/bin/env python3
"""Start a command fully detached (new session) so it survives the spawning shell.

Usage: detach.py <cwd> <logfile> <binary> [args...]
"""
import os
import subprocess
import sys

cwd, logfile, binary = sys.argv[1], sys.argv[2], sys.argv[3]
args = sys.argv[4:]

pid = os.fork()
if pid == 0:
    os.setsid()
    log = open(logfile, "ab")
    subprocess.Popen([binary, *args], cwd=cwd,
                     stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT)
    sys.exit(0)
os.waitpid(pid, 0)
