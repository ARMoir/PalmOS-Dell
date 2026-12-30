package com.palmosdell;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static com.palmosdell.LauncherBatteryCheck.*;

/** Run the actual 68K PRC in the optional disposable rePalm session. */
public final class GuestNetworkCheck {
    public static void main(String[] args) throws Exception {
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(18000);
            String probe=Path.of(args[1]).resolveSibling("NetCheck.prc").toString();
            if(new ProcessBuilder("python3","tools/net-check.py",probe,"--host","localhost",
                    "--port",String.valueOf(server.getLocalPort())).inheritIO().start().waitFor()!=0)
                throw new AssertionError("Probe build");
            byte[] request="HEAD / HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n".getBytes(US_ASCII);
            byte[] response="HTTP/1.0 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(US_ASCII);
            FutureTask<Void> serve=new FutureTask<>(()->{
                try(Socket peer=server.accept()) {
                    peer.setSoTimeout(4000);
                    if(!Arrays.equals(peer.getInputStream().readNBytes(request.length),request))
                        throw new AssertionError("Unexpected guest request");
                    peer.getOutputStream().write(response);
                }
                return null;
            });
            new Thread(serve).start();
            int mb=args.length>2?Integer.parseInt(args[2]):32;
            boolean expanded=args.length>3&&args[3].equals("expanded");
            int start=expanded?Core.startExpandedProfile(args[0],args[1],"","",false,mb):
                Core.startMemoryProfile(args[0],args[1],"","",false,mb);
            if(start!=0) throw new AssertionError("Restore: "+mb+" MiB, expanded="+expanded);
            Core.performance(true);
            Core.network(true,true);
            pump(500);
            if(Core.install(probe)!=0) throw new AssertionError("PRC install");
            pump(600);
            if(!Core.softReset())throw new AssertionError("Soft reset");
            pump(9000);
            // Launching the installed probe after reboot verifies that it survived.
            tap(35,520); // refresh the launcher
            tap(422,20); tap(302,182); // Unfiled
            tap(225,95); // Net Check, between FileZ and yCPUBench in this ROM
            for(int i=0;i<40 && Core.networkDiagnostics()[6]==0;i++) pump(100);
            int[] n=Core.networkDiagnostics();
            System.out.println("Guest Net Check "+mb+" MiB, expanded="+expanded+" "+Arrays.toString(n));
            if(n[3]!=1 || n[4]!=1 || n[5]!=request.length || n[6]!=response.length || n[7]!=0 || n[9]==0)
                throw new AssertionError("Guest HTTP exchange");
            serve.get(2,TimeUnit.SECONDS);
            tap(70,438); // dismiss the Palm success alert
            pump(400);
            if(Core.networkDiagnostics()[2]!=0)throw new AssertionError("Leaked socket");
        }
    }
}
