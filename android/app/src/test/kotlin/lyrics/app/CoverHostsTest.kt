package lyrics.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** The desktop's cases (test_cover_hosts.py). */
class CoverHostsTest {
    @Test fun aMusicServicesCoversAreLoaded() = assertEquals(emptyList<String>(), listOf(
        "https://i.scdn.co/image/ab67616d0000b273", "https://image-cdn-ak.spotifycdn.com/image/x", "https://mosaic.scdn.co/640/x",
        "https://is1-ssl.mzstatic.com/image/thumb/Music/a/600x600bb.jpg", "https://cdn-images.dzcdn.net/images/cover/a/500x500.jpg",
        "https://yt3.googleusercontent.com/abc=w544", "https://lh3.googleusercontent.com/abc", "https://i.ytimg.com/vi/x/maxresdefault.jpg",
        "https://coverartarchive.org/release-group/x/front-500", "https://i1.sndcdn.com/artworks-x.jpg", "https://f4.bcbits.com/img/a1.jpg",
        "https://resources.tidal.com/images/x/640x640.jpg", "https://I.SCDN.CO:443/image/x").filterNot { CoverHosts.known(it) })

    @Test fun nobodyElsesAre() = assertEquals(emptyList<String>(), listOf(
        "https://jellyfin.example.org/Items/1/Images/Primary?api_key=k", "http://i.scdn.co/image/x", "https://scdn.co.example.org/x",
        "https://evilscdn.co/x", "https://i.scdn.co@example.org/x", "https://example.org\\@i.scdn.co/x", "https://i.scdn.co:8443/x",
        "https://4.3.2.1.bc.googleusercontent.com/x", "https://example.org/?u=https://i.scdn.co/x", "https://203.0.113.9/a.jpg",
        "https://[::1]/a.jpg", "https://i.scdn.co:x/a", "file:///home/x/a.jpg", "https://", "").filter { CoverHosts.known(it) })
}
