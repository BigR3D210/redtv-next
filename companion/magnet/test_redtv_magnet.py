import unittest
import threading
import tempfile
import http.client
import secrets
from pathlib import Path
from http.server import ThreadingHTTPServer
import libtorrent as lt
from redtv_magnet import private_ip, valid_magnet, make_session, add_magnet, wait_metadata, PieceReader, make_handler, media_indices

class MagnetTests(unittest.TestCase):
    def test_validation(self):
        self.assertTrue(valid_magnet("magnet:?xt=urn:btih:"+"a"*40))
        self.assertFalse(valid_magnet("https://example.test/video"))
        self.assertTrue(private_ip("192.168.1.30"))
        self.assertFalse(private_ip("8.8.8.8"))
    def test_local_magnet_range_without_full_file(self):
        with tempfile.TemporaryDirectory() as src, tempfile.TemporaryDirectory() as dst:
            data=secrets.token_bytes(1024*1024)
            path=Path(src)/"synthetic.mp4"
            path.write_bytes(data)
            fs=lt.file_storage();lt.add_files(fs,str(path))
            meta=lt.create_torrent(fs,16384)
            lt.set_piece_hashes(meta,src)
            ti=lt.torrent_info(lt.bencode(meta.generate()))
            seed=make_session(local_only=True)
            receiver=make_session(local_only=True)
            params=lt.add_torrent_params();params.ti=ti;params.save_path=src
            params.flags=(params.flags|lt.torrent_flags.seed_mode)&~(lt.torrent_flags.paused|lt.torrent_flags.auto_managed)
            h=seed.add_torrent(params)
            target=add_magnet(receiver,lt.make_magnet_uri(ti),dst)
            target.connect_peer(("127.0.0.1",seed.listen_port()))
            info=wait_metadata(target,20)
            self.assertEqual(media_indices(info),[0])
            reader=PieceReader(receiver,target,info,0)
            token="private-test-token"
            server=ThreadingHTTPServer(("127.0.0.1",0),make_handler(reader,token));server.daemon_threads=True
            thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
            try:
                def fetch(path,method="GET",headers=None):
                    c=http.client.HTTPConnection("127.0.0.1",server.server_port,timeout=25)
                    c.request(method,path,headers=headers or {});r=c.getresponse(); result=(r.status,dict(r.getheaders()),r.read());c.close();return result
                status,headers,body=fetch("/"+token+"/synthetic.mp4",headers={"Range":"bytes=2048-4095"})
                self.assertEqual((status,body),(206,data[2048:4096]))
                self.assertEqual(headers["Content-Range"],f"bytes 2048-4095/{len(data)}")
                self.assertEqual(fetch("/wrong/synthetic.mp4")[0],404)
                self.assertEqual(fetch("/"+token+"/synthetic.mp4","HEAD")[2],b"")
                self.assertEqual(fetch("/"+token+"/synthetic.mp4",headers={"Range":"bytes=2000000-"})[0],416)
                self.assertLess(target.status().total_done,len(data))
                reader.prime(lead_bytes=65536,tail_bytes=16384,timeout=20,report=lambda _:None)
                self.assertTrue(target.have_piece(info.map_file(0,0,1).piece))
                self.assertTrue(target.have_piece(info.map_file(0,len(data)-1,1).piece))
            finally:
                server.shutdown();server.server_close();thread.join()
                receiver.remove_torrent(target);seed.remove_torrent(h)

if __name__=="__main__":unittest.main()
