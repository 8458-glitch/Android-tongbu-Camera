# 同步录像（RecSyncNG 中文定制版）

基于开源项目 **RecSyncNG** 二次开发的安卓多机位毫秒级同步录像 App，专为**手语多机位采集**（正面 + 左侧面 / 右侧面）等场景优化。

## 项目来源与致谢（Attribution）

本项目遵循原仓库的 **Apache-2.0 License** 开源协议，完整保留上游版权与许可文件（见 [LICENSE](LICENSE) 与 [LICENSE_GOOGLE_RESEARCH](LICENSE_GOOGLE_RESEARCH)），并基于以下优秀开源项目二次开发：

* **直接上游**：[DFKI-SignLanguage/RecSyncNG](https://github.com/DFKI-SignLanguage/RecSyncNG)（德国人工智能研究中心 DFKI 手语研究组）
* **原始多机位项目**：[MobileRoboticsSkoltech/RecSync-android](https://github.com/MobileRoboticsSkoltech/RecSync-android)（Skoltech Mobile Robotics Lab）
* **底层同步库**：[google-research/libsoftwaresync](https://github.com/google-research/libsoftwaresync)（Google Research）

## 本版本新增与优化功能

* **全中文界面与交互重排**：桌面应用名改为「同步录像」，右侧控制栏支持上下滑动，常用参数（开始录像、主机状态、帧率、快门速度、感光度 ISO、锁定焦距）置顶。
* **同一 Wi-Fi 自动配对**：新增局域网 UDP 广播发现（`LanDiscoveryHelper`）与「局域网配对」弹窗，两台手机连同一 Wi-Fi 即可自动配对（亦支持手动输入主机 IP 或无网单机预览）。
* **真帧率切换与同步**：支持 `24 / 30 / 60 fps` 切换并通过 Camera2 `SessionConfiguration` 实际生效，同时同步下发至所有从机并更新相位周期。
* **默认连续自动对焦 + 一键锁焦**：默认开启 `CONTINUOUS_VIDEO` 连续自动对焦，点击「锁定焦距」可锁死当前焦距并同步给从机。
* **机位名称与取景框状态浮层**：支持预设「正面 / 左侧面 / 右侧面」及自定义机位名（写入视频与 CSV 文件名），取景框右上角实时显示机位名、Wi-Fi 名称、同步延迟与实时帧率。
* **Sony 风格四边红色录像框**：录像时主机和从机取景框四周同步显示完整红框与左上角 `● REC` 指示标。
* **录完自动入相册 & 主机一键拉取从机视频**：录像结束后自动刷新进系统图库；仅在主机端弹窗询问是否通过局域网 HTTP 将从机刚录制的 `.mp4` 与 `.csv` 同步回传至主机并加入主机相册。
* **全新定制图标**：反重力流光风格猫耳双镜头相机图标。

---

# RecSyncNG (Original README)

RecSyncNG is a video recording app with sub-millisecond synchronization accuracy for multiple Android smartphones,
useful for creating affordable and easy-to-setup multi-view camera systems for robotics, SLAM, 3D-reconstruction, panorama stitching.

RecSynchNG is a fork of the original [RecSynch-android](https://github.com/MobileRoboticsSkoltech/RecSync-android) project. Here is the [original README](README-orig.md).

The original project has been improved with a remote GUI allowing for remote control of the android devices, centralized video download capability,
 and a revised post-processing stage for the deployment of perfectly synchronized videos.

## Concept

The folowing picture depicts the organization of a recording setup.

![Conceptual network setup](Pics/Slide-NetworkConcept.png)

A set of Android devices act as "remote controlled cameras".
One device acts as "Leader" and is configure as HotSpot sharing its ethernet connection.
All other devices act as "Clients" and connect to the HotSpot WiFi network. No cables are needed.
The only cabled connection is between the Leader and a controlling desktop machine.
On the controlling machine runs a Remote Controller (together with a small http file server), which allows for the full management of the camera settings, recording control, and file download.

## Installation and setup

### Requirements

* A set of Android devices, _all of the same hardware type_, with Android version 10+. (We were able to compile and run on Android 8, but not tested since a while)
* Elect a _Leader_ android device:
  * must have an adaptor for Ethernet connection;
  * must be able to configure the ethernet with static IP address;
  * must be able to configure Hotspot (share Ethernet via WiFi):
    * not all devices can by default enable Hotspot without a SIM card. To circumvent some limited GUIs, we are using the `VPNHotspot` app.
* A laptop/PC with Python 3.9 and an ethernet adaptor

### Android devices installation and setup

* Install the RecSynchNG apk on all devices
* Go to the settings of your Android device `Settings -> Apps -> RecSynch`
  * and give permission to use `Camera` and `Files and Media`
* Select one device as _Leader_:
  * configure its Ethernet adaptor with:
    * Static IP: 192.168.5.2
    * Mask: 255.255.255.0
    * DNS: 192.168.5.1
    * Gateway: 192.168.5.1
  * Start a Wi-Fi hotspot, sharing the Ethernet connection.
* Connect all other android devices to the Hotspot WiFi network.

The master app should display now the connected clients and buttons for recording control


### Remote controlling PC installation and setup

Configure the ethernet adaptor of your PC as: 
* Static IP: 192.168.5.1
* Mask: 255.255.255.0
* Gateway 192.168.5.1

Connect via a physical ethernet cable the PC to the Master device.

Verify the Ethernet connection with Ping. E.g., from the PC, in a terminal

```
> ping 192.168.5.2

64 bytes from 192.168.5.2: icmp_seq=347 ttl=125 time=2.425 ms
64 bytes from 192.168.5.2: icmp_seq=348 ttl=125 time=2.233 ms
64 bytes from 192.168.5.2: icmp_seq=349 ttl=125 time=7.560 ms
64 bytes from 192.168.5.2: icmp_seq=350 ttl=125 time=2.288 ms
```


Setup a python environment using Python 3.9+.

```
cd path/to/RecSyncNG/PythonTools
python3 -m venv p3env-RecSynchNG
source p3env-RecSynchNG/bin/activate
pip install -r requirements.txt
```

For the post-processing of the videos, you need to install ffmpeg executable. E.g.:
* On Linux: `apt install ffmpeg`
* On Mac: `brew install ffmpeg`


## Usage

### Run the software

(Android) First, start the app on all Android devices:
* Wait a few seconds for synchronization;
* on client devices you should see the client ID and info about the connection status; 
* on the leader device you should see the list of connected clients.

TODO -- add screenshot(s)


Second, start the software on the controlling PC.

On one terminal **start the http file server**. It starts a small http server ready to receive the recorded files from the android devices:

```
cd path/to/RecSyncNG/PythonTools
source p3env-RecSynchNG/bin/activate
python FileServer.py
```

This server will store files in a directory `PythonTools/uploads`.


![Screenshot of the Remote Controller](Pics/Screenshot-Terminal-FileServer.png)

In another terminal, **start the remote controlling GUI** :

```
cd path/to/RecSyncNG/PythonTools
source p3env-RecSynchNG/bin/activate
python RemoteController.py
```

![Screenshot of the Remote Controller](Pics/RemoteController-GUI.png)


### Recording video

Using the GUI displayed on the device (original instructions):

1.  [Optional step] Press the ```calculate period``` button. The app will analyze frame stream and use the calculated frame period in further synchronization steps.
2.  Adjust exposure and ISO to your needs.
3.  Press the ```phase align``` button.
4.  Press the ```record video``` button to start synchronized video recording.
5.  Get videos from RecSync folder in smartphone root directory.

Using the Remote Controller (life is easier when sitting at your desk):

1. Set a `prefix` for your recording, like a name followed by a _Scene_ and _Take_ numbers.
2. Click on `Status` to verify if the leader device is properly connected and all clients available. 
3. On the Remote Controller, set the `Exposure` and `Sensitivity` parameters and click `Send`.
4. Start the autofocus to let the camera focus on your target. Stop the autofocus to fix the recording focal length.
5. **Important** before the first recording, and to repeat maybe every couple of minutes, click `Align Phases`. This will ask each device to synchronize the shutters and record in synch.
  * **Important** Wait for 5 seconds for the alignment to finish. There is no feedback for the alignment to be completed, so if you start recording when the alignment is still in progress, your videos might be misaligned!
6. Click `Record` to ask all devices to start recording.
7. Click `Stop` to stop your recording.
8. Click `Download` to receive on the local machine all the videos starting with the given `prefix`. 

You can now optionally click on `Play Leader` to open your local video player and verify that the recording went well.
To do so, you must first manually copy/paste the path to the upload directory in the text area above. (This procedure will be improved in future versions).

### Extraction and matching of the frames

TODO


## Citations / Credits

If you use this application, please cite [Sub-millisecond Video Synchronization of Multiple Android Smartphones](https://arxiv.org/abs/2107.00987):
```
@misc{akhmetyanov2021submillisecond,
      title={Sub-millisecond Video Synchronization of Multiple Android Smartphones}, 
      author={Azat Akhmetyanov and Anastasiia Kornilova and Marsel Faizullin and David Pozo and Gonzalo Ferrer},
      year={2021},
      eprint={2107.00987},
      archivePrefix={arXiv},
      primaryClass={cs.CV}
}
```

This work is based on "Wireless Software Synchronization of Multiple Distributed Cameras"

Reference code for the paper
[Wireless Software Synchronization of Multiple Distributed Cameras](https://arxiv.org/abs/1812.09366).
_Sameer Ansari, Neal Wadhwa, Rahul Garg, Jiawen Chen_, ICCP 2019.
