# JobTracker for iPhone

The iPhone version of JobTracker, written in SwiftUI. It needs iOS 17 or newer, and uses clear glass on iOS 26 and newer.

## Build

1. Copy `Local.swift.example` to `JobTracker/Local.swift` and put your server's address in it. Git ignores that copy.
2. Open `JobTracker.xcodeproj` in Xcode.
3. Under **Signing & Capabilities**, choose your own team. You may also need your own bundle identifier.
4. Pick your iPhone and press Run. With a free Apple account, the app has to be installed again every 7 days.

The server password is typed in the app's Settings and kept in the iPhone's Keychain. It is never in the code.

## Check

From this folder, on a Mac:

```sh
xcrun swiftc JobTracker/Logic.swift JobTracker/Model.swift JobTracker/Tools.swift JobTracker/Company.swift check.swift -parse-as-library -o /tmp/jobtracker-check && /tmp/jobtracker-check
```
