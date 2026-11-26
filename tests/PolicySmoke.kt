import com.v2ray.ang.ui.kurdvpn.ProfilePolicy

fun main() {
    val links = ProfilePolicy.extractLinks("hello vless://abcde12345#one\nvmess://01234567890123 foo vless://abcde12345#one")
    check(links.size == 2) { links }
    check(ProfilePolicy.protocol(links[0]) == "VLESS")
    check(ProfilePolicy.matchesDomain("m.facebook.com", "facebook.com"))
    check(!ProfilePolicy.matchesDomain("fakefacebook.com", "facebook.com"))
    check(!ProfilePolicy.allowDomain("evil/domain"))
    check(ProfilePolicy.allowDomain("dns.example.com"))
    check(ProfilePolicy.verdictForHttp(403) == ProfilePolicy.Verdict.REJECTED)
    check(ProfilePolicy.verdictForHttp(200) == ProfilePolicy.Verdict.REACHABLE)
    println("PASS: pure Kotlin policy tests")
}
