import XCTest
@testable import SilvrCore
final class CoreTests: XCTestCase {
    func testServerURLRejectsInsecureAndCredentials() throws {
        XCTAssertThrowsError(try ServerAddress("http://example.com"))
        XCTAssertThrowsError(try ServerAddress("https://a:b@example.com"))
        XCTAssertThrowsError(try ServerAddress("https://example.com/app?token=abc"))
        let server = try ServerAddress("https://silvrflix.devs.surf/jellyfin/")
        XCTAssertEqual(server.url("/Items", query: ["SearchTerm":"one & two"]).absoluteString, "https://silvrflix.devs.surf/jellyfin/Items?SearchTerm=one%20%26%20two")
    }
    func testResponseAndResume() throws {
        let data = Data("{\"Items\":[{\"Id\":\"abc\",\"Name\":\"Movie\",\"Type\":\"Movie\",\"RunTimeTicks\":1000000000,\"UserData\":{\"PlaybackPositionTicks\":250000000,\"IsFavorite\":true}}]}".utf8)
        let item = try JSONDecoder().decode(ItemPage.self, from: data).Items[0]
        XCTAssertEqual(item.resumeTicks, 250000000)
        XCTAssertEqual(item.progress, 0.25)
        XCTAssertEqual(item.UserData?.IsFavorite, true)
        XCTAssertTrue(item.playable)
        XCTAssertEqual(item.type, "Movie")
        let encoded = try JSONSerialization.jsonObject(with: JSONEncoder().encode(item)) as? [String: Any]
        XCTAssertEqual(encoded?["Type"] as? String, "Movie")
        XCTAssertNil(encoded?["type"])
        let series = try JSONDecoder().decode(MediaItem.self, from: Data(#"{"Id":"series","Name":"Series","Type":"Series"}"#.utf8))
        XCTAssertEqual(series.type, "Series")
        XCTAssertFalse(series.playable)
    }
    func testPlaybackRejectsExternalTranscodeURL() throws {
        let address = try ServerAddress("https://silvrflix.devs.surf/")
        XCTAssertThrowsError(try address.streamURL("https://elsewhere.example/video.m3u8", token: "not-leak"))
        let result = try address.streamURL("/Videos/abc/master.m3u8?MediaSourceId=x", token: "token")
        XCTAssertEqual(result.host, "silvrflix.devs.surf")
        XCTAssertTrue(result.absoluteString.contains("ApiKey=token"))
    }
    func testPlaybackProgressDoesNotEraseResumeBeforePlaying() {
        var p = PositionGuard(resume: 500000000)
        XCTAssertEqual(p.record(seconds: 0, actuallyStarted: false), 500000000)
        XCTAssertEqual(p.record(seconds: 51, actuallyStarted: true), 510000000)
        XCTAssertEqual(p.record(seconds: 0, actuallyStarted: true), 0)
    }
}
