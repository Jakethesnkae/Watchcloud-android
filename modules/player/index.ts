import {requireNativeModule, requireNativeView} from "expo"
import type {ComponentType, Ref} from "react"
import type {ViewProps} from "react-native"

/** ExoPlayer, on the screen behind Binjy's page. What it hears has the same names as in the Windows app, so the page treats both alike. */
export type FilmPlayer = {load(url: string, start: number, audio: number, sub: number): Promise<void>, stop(): Promise<void>, set(name: string, value: number): Promise<void>}
type FilmProps = ViewProps & {ref?: Ref<FilmPlayer>, onHeard(e: {nativeEvent: {name: string, data?: unknown}}): void}
export const Film: ComponentType<FilmProps> = requireNativeView<FilmProps>("BinjyPlayer")

/** Media servers that answer on the same network. */
export const near = () => requireNativeModule<{near(): Promise<{type: string, address: string}[]>}>("BinjyPlayer").near()

/** Hides or shows Android's own bars. */
export const full = (on: boolean) => requireNativeModule<{full(on: boolean): Promise<void>}>("BinjyPlayer").full(on)
