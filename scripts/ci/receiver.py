"""Stands in for the receiver: accepts the phone and prints every line it sends, with the time."""
import socket
import time

s = socket.socket()
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(('0.0.0.0', 8765))
s.listen(2)
t0 = time.time()
while True:
    c, who = s.accept()
    f = c.makefile('rwb')
    print('%6.1f hello %s' % (time.time() - t0, f.readline().decode().strip()), flush=True)
    f.write(b'OK\n')
    f.flush()
    try:
        for line in f:
            text = line.decode().rstrip('\n')
            if text != 'K':
                print('%6.1f %s' % (time.time() - t0, text.replace('\t', ' | ')), flush=True)
    except OSError as e:
        print('%6.1f %s' % (time.time() - t0, e), flush=True)
    print('%6.1f gone' % (time.time() - t0), flush=True)
