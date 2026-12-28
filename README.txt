O4 CAMERA update (copy each file into the same place in your repo, replacing the old one):

www/index.html                              -> www/index.html
native/voc/VocPlugin.java                   -> native/voc/VocPlugin.java        (changed: /cam/get and /cam/set)
native/voc/N3Session.java                   -> native/voc/N3Session.java        (changed: camera command + reply matching)
native/voc/UsbAccessoryController.java     -> native/voc/UsbAccessoryController.java (changed: cameraCommand)
native/voc/CamControl.java                  -> native/voc/CamControl.java       (NEW)
native/voc/protocol/Duml.java               -> native/voc/protocol/Duml.java    (NEW)

Dashboard: STREAM > O4 CAMERA tab (needs the N3 stream running).
Protocol bytes come from the MIT-licensed Open FPV Cast project (measured on O4 Lite / O4 Pro).
Tested: CRC code checked against your real captured packets, byte encoding and decoding with a simulated camera, dashboard in a browser with a mocked camera.
NOT tested: the Android build (Capacitor) and a real Air Unit. Test on the ground, propellers off.
