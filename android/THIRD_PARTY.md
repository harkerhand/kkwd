# Android floating navigation

The files under `app/src/main/kotlin/cn/harkerhand/kkwd/ui/floating/` are adapted from
[KernelSU Manager, dc48a9d7](https://github.com/tiann/KernelSU/tree/dc48a9d7b929957d5d0204390aaa1d4f6e37f8e6/manager/app/src/main/java/me/weishu/kernelsu/ui/component).
Credit to the KernelSU contributors. The package, glass tint, blur radius and dark theme binding were adjusted for kkwd.
The source project distributes the [GNU GPL v3](app/src/main/assets/licenses/KernelSU-GPL-3.0.txt).

The upstream files also identify [compose-miuix-ui](https://github.com/compose-miuix-ui/miuix)
and [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) as sources under
[Apache 2.0](app/src/main/assets/licenses/Apache-2.0.txt). Their attribution headers are retained.

The search overlay in `ui/GlassScreenSearch.kt` is adapted from KernelSU Manager
[GlassScreenSearch.kt](https://github.com/tiann/KernelSU/blob/dc48a9d7b929957d5d0204390aaa1d4f6e37f8e6/manager/app/src/main/java/me/weishu/kernelsu/ui/component/miuix/GlassScreenSearch.kt)
under the same GPL v3 license, with local back handling, insets and focus management.
