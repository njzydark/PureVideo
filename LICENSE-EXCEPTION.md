# Additional Permission under GNU GPL version 3 section 7

Copyright (C) 2026 njzydark (PureVideo Authors)

PureVideo is licensed under the GNU General Public License, version 3
([`LICENSE`](LICENSE)). As an additional permission under Section 7 of the
GNU General Public License, version 3 ("GPLv3"), the copyright holder hereby
grants you the following linking exceptions:

## 1. Qualcomm QNN / Hexagon Runtime Linking Exception

You have permission to link, combine, or dynamically load the Program (or any
work based on the Program) with the proprietary Qualcomm AI Engine Direct
(QNN) runtime libraries and Hexagon DSP skeleton binaries distributed by
Qualcomm Technologies, Inc. (such as `com.qualcomm.qti:qnn-runtime`,
`libQnnHtp.so`, `libQnnHtpV81Stub.so`, `libQnnHtpV81Skel.so`,
`libQnnSystem.so`, and vendor DSP RPC libraries such as `libcdsprpc.so`), and
to convey the resulting combined work, provided that:

1. You comply with all other terms of the GNU GPLv3 for all source code of
   the Program and your modifications to it; and
2. You clearly identify the proprietary Qualcomm QNN components and include
   Qualcomm's applicable license notices.

## 2. PICO Spatial SDK & OS System Runtime Exception

For the avoidance of doubt, you also have permission to link and convey the
Program with the official PICO Spatial SDK and PICO OS runtime libraries
required to run on PICO XR hardware, provided that you comply with the GNU
GPLv3 for all source code of the Program and your modifications to it.

## 3. B3110 Native Mono2Stereo Runtime Linking Exception

You have permission to link, combine, bundle, or dynamically load the Program
(or any work based on the Program) with the precompiled B3110 native
Mono2Stereo runtime libraries (`libmono2stereo_jni.so`,
`libmono2stereo_module.so`, `libdmabufheap.so`, and matching C++ standard
runtime libraries) together with the Qualcomm QNN runtime covered by Section 1,
and to convey the resulting combined work, provided that:

1. You comply with all other terms of the GNU GPLv3 for all source code of
   the Program and your modifications to it; and
2. Pretrained Mono2Stereo model assets are **not** bundled or redistributed in
   this repository or APK; on B3110 devices, compatible model assets are
   extracted at runtime from the device's own read-only system player APK into
   app-private storage.
