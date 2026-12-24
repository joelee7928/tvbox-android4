#!/bin/sh
exec ./gradlew-real :app:assembleArmeabiGenericNormalWithsourceDebug :app:assembleArmeabiGenericNormalNosourceDebug --no-daemon -x lint --stacktrace "$@"
