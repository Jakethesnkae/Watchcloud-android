import {copyFileSync, mkdirSync} from "node:fs"
import type {ExpoConfig} from "expo/config"
import {AndroidConfig, withAndroidColors, withAndroidManifest, withAndroidStyles, withDangerousMod, type ConfigPlugin} from "expo/config-plugins"
import {version} from "./package.json"

// Expo makes the Android project from this file, so there is no Java to keep here. The one Kotlin file is ExoPlayer's, in modules/player.

/** One app for phones, tablets and TVs: a TV lists only apps that ask for its launcher and bring a banner. */
const withTV: ConfigPlugin = config => withDangerousMod(withAndroidManifest(config, c => {
  const app = AndroidConfig.Manifest.getMainApplicationOrThrow(c.modResults), main = AndroidConfig.Manifest.getMainActivityOrThrow(c.modResults)
  // Turning the device or connecting a remote must not start the app over, because that would leave the room.
  main.$["android:configChanges"] += "|navigation|density|fontScale|layoutDirection|locale"
  app.$["android:banner"] = "@drawable/banner"
  main["intent-filter"]!.find(f => f.category?.some(k => k.$["android:name"] === "android.intent.category.LAUNCHER"))!.category!.push({$: {"android:name": "android.intent.category.LEANBACK_LAUNCHER"}})
  c.modResults.manifest["uses-feature"] = ["android.hardware.touchscreen", "android.software.leanback"].map(name => ({$: {"android:name": name, "android:required": "false"}}))
  return c
}), ["android", c => {
  const to = c.modRequest.platformProjectRoot + "/app/src/main/res/drawable-xhdpi"
  mkdirSync(to, {recursive: true}); copyFileSync("assets/banner.png", to + "/banner.png")
  return c
}])

/** Dark from the first moment, dialogs included. */
const withDark: ConfigPlugin = config => withAndroidColors(withAndroidStyles(config, c => {
  const [app, launch] = ["AppTheme", "Theme.App.SplashScreen"].map(name => c.modResults.resources.style!.find(s => s.$.name === name)!)
  app.$.parent = "Theme.AppCompat.NoActionBar"
  launch.item = [{$: {name: "android:windowBackground"}, _: "@color/ground"}]
  return c
}), c => { c.modResults = AndroidConfig.Colors.assignColorValue(c.modResults, {name: "ground", value: "#101012"}); return c })

const config: ExpoConfig = {
  name: "Binjy",
  slug: "binjy",
  version,
  scheme: "binjy",   // "Open in the Binjy app" on invite links: binjy:https://address/#/room/…
  icon: "assets/icon.png",
  platforms: ["android"],
  android: {
    package: "io.github.jakethesnkae.binjy",
    versionCode: 8,
    allowBackup: false,
    adaptiveIcon: {foregroundImage: "assets/icon-front.png", backgroundColor: "#ffffff"},
    blockedPermissions: ["android.permission.SYSTEM_ALERT_WINDOW", "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE", "android.permission.VIBRATE"],
  },
  plugins: [
    // Plain http is allowed because many people run Binjy at home without a certificate.
    ["expo-build-properties", {android: {minSdkVersion: 26, usesCleartextTraffic: true, enableMinifyInReleaseBuilds: true, enableShrinkResourcesInReleaseBuilds: true, useLegacyPackaging: true}}],
  ],
}
export default withDark(withTV(config))
