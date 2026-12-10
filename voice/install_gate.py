"""Install the tiny local audio gate over the already pinned SSH endpoint."""
import hashlib
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from bridge import Speaker, NO_WINDOW


def main():
    speaker = Speaker()
    speaker.shell('true')
    apk = Path(__file__).resolve().parent / 'build/lx04-voicegate.apk'
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    with apk.open('rb') as source:
        installed = subprocess.run(speaker.prefix + ['pm install -r -S ' + str(apk.stat().st_size)],
            stdin=source, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60, creationflags=NO_WINDOW)
    if installed.returncode or b'Success' not in installed.stdout:
        raise RuntimeError('Voice gate install failed')
    remote = speaker.shell('p=$(pm path io.lx04.voicegate | head -n 1 | cut -d : -f 2); sha256sum "$p"').split()[0]
    if remote != digest:
        raise RuntimeError('Installed gate SHA-256 mismatch')
    speaker.shell('pm grant io.lx04.voicegate android.permission.READ_LOGS')
    print('Voice gate installed; APK hash verified and READ_LOGS granted.')


if __name__ == '__main__':
    main()
