package io.pclnt.ui;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/** Offline, approximate country from sapics/ip-location-db user-country (PDDL 1.0).
 *  See tools/pack-server-regions.py. No player address is sent to a lookup service. */
final class ServerRegions {
    private static class IPv4 { static final byte[] DATA=read(4); }
    private static class IPv6 { static final byte[] DATA=read(6); }
    private static byte[] read(int version){
        try(var stream=ServerRegions.class.getResourceAsStream("/io/pclnt/server/country-v"+version+".gz")){
            if(stream!=null)try(var zip=new GZIPInputStream(stream)){return zip.readAllBytes();}
        }catch(IOException e){ServerData.log(e);}
        return new byte[0];
    }
    static String lookup(String literal){
        if(!literal.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}|[0-9a-fA-F:]*:[0-9a-fA-F:.]+"))return "—";
        try{
            var ip=InetAddress.getByName(literal);
            if(ip.isLoopbackAddress())return "本机";
            if(ip.isSiteLocalAddress()||ip.isLinkLocalAddress())return "局域网";
            var bytes=ip.getAddress();
            var data=bytes.length==4?IPv4.DATA:IPv6.DATA;
            int width=bytes.length+2,lo=0,hi=data.length/width;
            while(lo<hi){
                int mid=(lo+hi)>>>1;
                if(Arrays.compareUnsigned(data,width*mid,width*mid+bytes.length,bytes,0,bytes.length)<=0)lo=mid+1;
                else hi=mid;
            }
            if(lo==0)return "—";
            String code=new String(data,width*lo-2,2,StandardCharsets.US_ASCII);
            return switch(code){
                case "--"->"—";case "CN"->"中国大陆";case "TW"->"中国台湾";case "HK"->"中国香港";case "MO"->"中国澳门";
                default->Locale.of("",code).getDisplayCountry(Locale.SIMPLIFIED_CHINESE);
            };
        }catch(IOException e){return "—";}
    }
}
