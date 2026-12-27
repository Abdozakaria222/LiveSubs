"""Speaks a sound file into the microphone of a running Android emulator, again and again, through the emulator's
own control interface (started with "-grpc 8554")."""
import glob
import os
import subprocess
import sys
import time
import wave

import grpc
import grpc_tools
from grpc_tools import protoc

sdk = os.environ.get('ANDROID_HOME', '/usr/local/lib/android/sdk') + '/emulator/lib'
protoc.main(['', '-I' + sdk, '-I' + os.path.dirname(grpc_tools.__file__) + '/_proto', '--python_out=/tmp', '--grpc_python_out=/tmp',
             'emulator_controller.proto'])
sys.path.insert(0, '/tmp')
import emulator_controller_pb2 as pb  # noqa: E402
import emulator_controller_pb2_grpc as rpc  # noqa: E402

RATE = 44100
subprocess.run(['ffmpeg', '-nostdin', '-loglevel', 'error', '-y', '-i', sys.argv[1], '-ac', '1', '-ar', str(RATE), '/tmp/mic.wav'], check=True)
sound = wave.open('/tmp/mic.wav').readframes(1 << 30)
form = pb.AudioFormat(samplingRate=RATE, channels=pb.AudioFormat.Mono, format=pb.AudioFormat.AUD_FMT_S16)


def packets():
    size, start, sent = RATE * 2 // 25, time.time(), 0          # 40 ms each
    while True:
        for i in range(0, len(sound), size):
            part = sound[i:i + size]
            yield pb.AudioPacket(format=form, timestamp=int(time.time() * 1e6), audio=part)
            sent += len(part)
            if sent // (RATE * 20) != (sent - len(part)) // (RATE * 20):
                print('%d s spoken in %.0f s' % (sent / 2 / RATE, time.time() - start), flush=True)
            time.sleep(max(0.0, start + sent / 2 / RATE - 0.2 - time.time()))
        print('once through', flush=True)


token = ''
for f in glob.glob(os.path.expanduser('~/.android/avd/running/pid_*.ini')) + glob.glob('/run/user/*/avd/running/pid_*.ini') \
        + glob.glob('/tmp/android-*/avd/running/pid_*.ini'):
    for line in open(f):
        if line.startswith('grpc.token='):
            token = line.split('=', 1)[1].strip()
print('token found' if token else 'no token needed', flush=True)
stub = rpc.EmulatorControllerStub(grpc.insecure_channel('127.0.0.1:8554'))
while True:
    try:
        stub.injectAudio(packets(), metadata=[('authorization', 'Bearer ' + token)] if token else [])
    except grpc.RpcError as e:
        print(e.code(), e.details(), flush=True)
        time.sleep(3)
