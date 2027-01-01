# RedTV Magnet Link Streamer

A private, on-demand relay for torrents you are authorized to download and share. The laptop handles the BitTorrent pieces; RedTV plays a normal HTTP video stream. No router port forwarding or TV storage is needed. The helper waits for verified startup pieces at the beginning and end of the chosen file, shows the peer count and speed, then serves verified byte ranges while the chosen file downloads progressively. If the startup buffer cannot be filled within three minutes it reports that playback has not started instead of making the TV repeatedly time out. Playback requires enough peers, laptop disk space and a video format the TV supports.

## Launch on Windows

On the configured laptop, double-click **RedTV Magnet Streamer.cmd** on the Desktop. Paste a magnet URI, then choose a video file if there are several.

On the TV, go to **Tools → Edit from laptop or phone**. Enter its displayed HTTP address and pairing code in the helper to send playback. Alternatively, copy the printed private stream URL and use **Tools → Open a link** or the paired laptop editor's Play on TV form.

Keep the helper window and laptop awake; Ctrl+C stops serving and torrent activity. Temporary pieces are saved under the operating system temp directory; the helper attempts to remove them when it exits. BitTorrent peers can see your IP and receive pieces during the session. The relay binds only to your selected private LAN interface, requires a random file link, and does not open router ports or run at startup.

For a different laptop, create a Python 3.12 virtual environment and install the pinned package:
    py -3.12 -m venv .venv
    .venv\Scripts\python.exe -m pip install -r requirements.txt
    .venv\Scripts\python.exe redtv_magnet.py

Tests use synthetic data and two local BitTorrent peers with DHT and local discovery disabled:
    .venv\Scripts\python.exe -m unittest -v test_redtv_magnet.py

A legal, well-seeded video and actual TV playback should be verified separately.
