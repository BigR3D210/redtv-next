"""RedTV local magnet relay. Only use media you have permission to share."""
import gc
import http.client
import ipaddress
import json
import mimetypes
import os
import re
import secrets
import socket
import tempfile
import threading
import time
from getpass import getpass
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, urlencode, urlsplit
import libtorrent as lt

VIDEO={".mp4",".mkv",".webm",".mov",".m4v",".ts"}
LAN=[ipaddress.ip_network(x) for x in ("10.0.0.0/8","172.16.0.0/12","192.168.0.0/16")]
def private_ip(value):
    try: return any(ipaddress.ip_address(value) in net for net in LAN)
    except ValueError: return False

def valid_magnet(value):
    if len(value)>32768:return False
    try:
        u=urlsplit(value)
        return u.scheme=="magnet" and any(re.fullmatch(r"urn:btih:(?:[a-f0-9]{40}|[a-z2-7]{32})|urn:btmh:1220[a-f0-9]{64}",x,re.I) for x in parse_qs(u.query).get("xt",[]))
    except ValueError:return False

def make_session(local_only=False,address=None):
    listen="127.0.0.1:0" if local_only else f"{address or '0.0.0.0'}:0"
    settings={"listen_interfaces":listen,
       "enable_dht":not local_only,"enable_lsd":False,"enable_upnp":False,"enable_natpmp":False,
       "enable_incoming_utp":not local_only,"enable_outgoing_utp":not local_only,"connections_limit":65,
       "allow_multiple_connections_per_ip":local_only,"alert_mask":int(lt.alert.category_t.storage_notification|lt.alert.category_t.error_notification|lt.alert.category_t.status_notification)}
    if address and not local_only:settings["outgoing_interfaces"]=address
    return lt.session(settings)

def add_magnet(session,magnet,cache):
    if not valid_magnet(magnet):raise ValueError("Paste a valid BitTorrent magnet link.")
    p=lt.parse_magnet_uri(magnet)
    p.save_path=cache
    p.flags=(p.flags|lt.torrent_flags.default_dont_download)&~(lt.torrent_flags.paused|lt.torrent_flags.auto_managed)
    return session.add_torrent(p)

def wait_metadata(handle,timeout=120):
    until=time.monotonic()+timeout
    while time.monotonic()<until:
        st=handle.status()
        if st.has_metadata:return handle.torrent_file()
        if st.errc.value():raise RuntimeError(st.errc.message())
        time.sleep(.25)
    raise TimeoutError("No metadata received. Try a well-seeded authorized torrent.")

class PieceReader:
    def __init__(self,session,handle,info,index):
        self.session,self.handle,self.info,self.index=session,handle,info,index
        files=info.files()
        self.name=Path(files.file_path(index)).name
        self.size=files.file_size(index)
        self.lock=threading.Lock()
    def pieces_for(self,start,end):
        first=self.info.map_file(self.index,start,1).piece
        last=self.info.map_file(self.index,end,1).piece
        return range(first,last+1)
    def prime(self,lead_bytes=16*1024**2,tail_bytes=2*1024**2,timeout=180,report=print):
        # Keep downloading the selected video progressively, but no other files.
        self.handle.prioritize_files([4 if i==self.index else 0 for i in range(self.info.files().num_files())])
        self.handle.set_flags(lt.torrent_flags.sequential_download)
        needed=sorted(set(self.pieces_for(0,min(self.size,lead_bytes)-1))|
                      set(self.pieces_for(max(0,self.size-tail_bytes),self.size-1)))
        deadline=time.monotonic()+timeout; next_report=0
        while time.monotonic()<deadline:
            st=self.handle.status()
            if st.errc.value():raise IOError(st.errc.message())
            missing=[piece for piece in needed if not self.handle.have_piece(piece)]
            if not missing:
                report("Startup buffer ready.")
                return
            if time.monotonic()>=next_report:
                # Reapply deadlines since asynchronous file priority updates can reset them.
                for n,piece in enumerate(missing):self.handle.set_piece_deadline(piece,n*100)
                report(f"Buffer {len(needed)-len(missing)}/{len(needed)} pieces | {st.num_peers} peers, {st.num_seeds} seeds | {st.download_rate/1024:.0f} KB/s | {st.total_done/1024**2:.1f} MB downloaded")
                next_report=time.monotonic()+4
            time.sleep(.25)
        raise TimeoutError("The torrent could not supply the startup buffer. Try a well-seeded authorized torrent or check your network; playback has not started.")
    def iter_range(self,start,end):
        remaining=end-start+1
        while remaining>0:
            req=self.info.map_file(self.index,start,min(remaining,self.info.piece_length()))
            piece=self.read_piece(req.piece)
            n=min(remaining,len(piece)-req.start)
            if n<=0:raise IOError("Invalid torrent piece")
            yield piece[req.start:req.start+n]
            start+=n;remaining-=n
    def read_piece(self,index):
        with self.lock:
            # libtorrent returns a verified piece via read_piece_alert, never stream sparse/unverified disk bytes.
            self.session.pop_alerts()
            if self.handle.have_piece(index):self.handle.read_piece(index)
            else:self.handle.set_piece_deadline(index,0,lt.deadline_flags_t.alert_when_available)
            until=time.monotonic()+14
            while time.monotonic()<until:
                self.session.wait_for_alert(1000)
                for a in self.session.pop_alerts():
                    if isinstance(a,lt.read_piece_alert) and a.piece==index and a.handle==self.handle:
                        if a.error.value():raise IOError(a.error.message())
                        return bytes(a.buffer)
            raise TimeoutError("Torrent peers did not deliver the requested video data.")

def byte_range(value,size):
    if not value:return 0,size-1,False
    m=re.fullmatch(r"bytes=(\d*)-(\d*)",value)
    if not m or not any(m.groups()):raise ValueError("Range")
    a,b=m.groups()
    if not a:
        n=int(b)
        if n<=0:raise ValueError("Range")
        return max(0,size-n),size-1,True
    start=int(a);end=min(size-1,int(b)) if b else size-1
    if start>=size or end<start:raise ValueError("Range")
    return start,end,True

def make_handler(reader,token):
    expected="/"+token+"/"+quote(reader.name,safe="")
    class StreamHandler(BaseHTTPRequestHandler):
        def log_message(self,*args):pass
        def do_HEAD(self):self.media(False)
        def do_GET(self):self.media(True)
        def media(self,body):
            if not secrets.compare_digest(self.path,expected):
                self.send_error(404);return
            try:start,end,partial=byte_range(self.headers.get("Range"),reader.size)
            except ValueError:
                self.send_response(416);self.send_header("Content-Range",f"bytes */{reader.size}");self.send_header("Content-Length","0");self.end_headers();return
            if body:
                try:
                    chunks=reader.iter_range(start,end)
                    first=next(chunks)
                except (OSError,TimeoutError,StopIteration):
                    self.send_response(503);self.send_header("Retry-After","3");self.send_header("Content-Length","0");self.end_headers();return
            try:
                self.send_response(206 if partial else 200)
                self.send_header("Content-Type",mimetypes.guess_type(reader.name)[0] or "application/octet-stream")
                self.send_header("Content-Length",str(end-start+1));self.send_header("Accept-Ranges","bytes");self.send_header("Cache-Control","no-store")
                if partial:self.send_header("Content-Range",f"bytes {start}-{end}/{reader.size}")
                self.end_headers()
                if body:
                    self.wfile.write(first)
                    for chunk in chunks:self.wfile.write(chunk)
            except (OSError,TimeoutError,StopIteration):
                self.close_connection=True
    return StreamHandler

def send_to_tv(address,code,url,name):
    editor=urlsplit(address)
    if editor.scheme!="http" or not private_ip(editor.hostname or "") or not editor.port or editor.username or editor.password or editor.path not in ("","/") or editor.query or editor.fragment:
        raise ValueError("Use the private HTTP address shown by RedTV Edit on Laptop.")
    if not re.fullmatch(r"\d{6}",code):raise ValueError("Enter the six-digit code from your TV.")
    def call(method,path,fields=None,headers=None):
        c=http.client.HTTPConnection(editor.hostname,editor.port,timeout=30)
        try:
            h=dict(headers or {})
            if fields is not None:h["Content-Type"]="application/x-www-form-urlencoded"
            c.request(method,path,urlencode(fields) if fields is not None else None,h)
            r=c.getresponse()
            return r.status,r.getheader("Set-Cookie"),r.read()
        finally:c.close()
    status,cookie,_=call("POST","/pair",{"code":code})
    if status!=200 or not cookie or not cookie.startswith("redtv="):raise RuntimeError("Pairing failed. Reopen the editor.")
    auth={"Cookie":cookie.split(";")[0]}
    status,_,data=call("GET","/api",headers=auth)
    if status!=200:raise RuntimeError("TV editor session expired.")
    auth["X-CSRF-Token"]=json.loads(data)["csrf"]
    status,_,_=call("POST","/play",{"url":url,"name":name,"kind":"video"},auth)
    if status!=200:raise RuntimeError("TV refused playback.")

def media_indices(info):
    f=info.files()
    return [i for i in range(f.num_files()) if Path(f.file_path(i)).suffix.lower() in VIDEO
            and f.file_size(i)>0 and not (f.file_flags(i) & (lt.file_storage.flag_pad_file | lt.file_storage.flag_symlink))]

def main():
    print("RedTV Magnet Link Streamer | only authorized video")
    print("Peers may see your IP and receive video pieces while the relay runs; stop it with Ctrl+C.")
    magnet=input("Paste magnet link: ").strip()
    if not valid_magnet(magnet):raise ValueError("Invalid magnet link.")
    addresses=sorted({x[4][0] for x in socket.getaddrinfo(socket.gethostname(),None,socket.AF_INET) if private_ip(x[4][0])})
    if not addresses:raise RuntimeError("No home LAN IPv4 address found.")
    if len(addresses)>1:
        print("\n".join(f"{i+1}. {a}" for i,a in enumerate(addresses)))
        address=addresses[int(input("Choose home LAN: "))-1]
    else:address=addresses[0]
    cache=tempfile.TemporaryDirectory(prefix="redtv-magnet-",ignore_cleanup_errors=True)
    session=make_session(address=address)
    handle=None;server=None;reader=None
    try:
        handle=add_magnet(session,magnet,cache.name)
        print("Waiting for metadata from peers...")
        info=wait_metadata(handle)
        f=info.files()
        items=media_indices(info)
        if not items:raise ValueError("No supported video in this torrent.")
        for n,i in enumerate(items,1):print(f"{n}. {Path(f.file_path(i)).name} ({f.file_size(i)/1024**3:.2f} GB)")
        index=0 if len(items)==1 else int(input("Choose video: "))-1
        if not 0<=index<len(items):raise ValueError("Invalid video choice.")
        reader=PieceReader(session,handle,info,items[index])
        print("Preparing the beginning and end of the video before sending it to the TV...")
        reader.prime()
        token=secrets.token_urlsafe(32)
        server=ThreadingHTTPServer((address,0),make_handler(reader,token));server.daemon_threads=True
        thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
        url=f"http://{address}:{server.server_port}/{token}/{quote(reader.name,safe='')}"
        print("\nPrivate stream link:\n"+url)
        editor=input("\nRedTV Edit on Laptop address (Enter to paste link manually): ").strip()
        if editor:
            try:
                send_to_tv(editor,getpass("TV pairing code: ").strip(),url,reader.name)
                print("Playback sent to TV. Please allow time to buffer.")
            except Exception as exc:print(f"Direct handoff failed: {exc}. Paste the stream link in RedTV instead.")
        print("Keep the laptop awake and this window open. Ctrl+C stops playback and torrent activity.")
        while True:
            time.sleep(15)
            st=handle.status()
            print(f"Streaming | {st.num_peers} peers | {st.download_rate/1024:.0f} KB/s | {st.total_done/1024**2:.1f} MB downloaded",flush=True)
    finally:
        if server:server.shutdown();server.server_close()
        session.pause()
        if handle:session.remove_torrent(handle)
        reader=handle=server=session=None
        gc.collect()
        cache.cleanup()

if __name__=="__main__":
    try:main()
    except KeyboardInterrupt:print("\nStreaming stopped.")
    except Exception as err:print("RedTV Magnet: "+str(err));raise SystemExit(1)
