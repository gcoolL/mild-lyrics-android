package lyrics.player

import kotlin.test.Test

/** Live, only with MILD_LIVE=1: a video found by the title and channel a YouTube app's session gives. */
class CaptionsProbe {
    @Test
    fun probe() {
        if (System.getenv("MILD_LIVE") != "1") return
        println("FIND " + YouTubeVideos.find("Maps I Find R̶E̶D̶A̶C̶T̶E̶D̶", "JackSucksAtGeography", 0.0))
        println("FIND2 " + YouTubeVideos.find("Maps I Find R̶E̶D̶A̶C̶T̶E̶D̶", "", 0.0))
        val h = org.schabi.newpipe.extractor.ServiceList.YouTube.searchQHFactory.fromQuery("Maps I Find R̶E̶D̶A̶C̶T̶E̶D̶",
            listOf(org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        for (i in org.schabi.newpipe.extractor.search.SearchInfo.getInfo(org.schabi.newpipe.extractor.ServiceList.YouTube, h).relatedItems.take(3))
            println("HIT ${i.name} | ${(i as? org.schabi.newpipe.extractor.stream.StreamInfoItem)?.uploaderName} | ${i.url}")
    }
}
