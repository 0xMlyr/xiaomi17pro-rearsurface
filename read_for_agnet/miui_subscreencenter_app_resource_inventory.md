# subscreencenter.apk 反编译资源清单

> 路径: `Decompile File\com_miui_subscreencenter\`

---

## 目录树概览

```
resources/
├── AndroidManifest.xml
├── DebugProbesKt.bin
├── assets/
│   ├── dexopt/               (baseline.prof, baseline.profm)
│   ├── fonts/                (misymbol_vf.ttf)
│   ├── images/               (3 个 PNG)
│   ├── models/               (3 个 .glb 3D 模型)
│   ├── shaders/              (18 个 .spv Vulkan 着色器)
│   ├── smart_assistant/      (11 个智能助手图标数据)
│   ├── pin_show_pandora.pag
│   └── pin_show_popsicle.pag
├── kotlin/                   (kotlin 内置定义)
├── lib/arm64-v8a/            (5 个 .so 原生库)
├── META-INF/                 (签名、版本信息)
├── res/
│   ├── anim/                 (87 个动画 XML)
│   ├── animator/             (35 个属性动画 XML)
│   ├── color/                (~200+ 颜色状态 XML)
│   ├── color-night/          (4 个夜间颜色 XML)
│   ├── drawable/             (~350+ 可绘制对象 XML + 3 个位图)
│   ├── drawable-anydpi/      (5 个 XML)
│   ├── drawable-hdpi/        (低分辨率位图)
│   ├── drawable-ldrtl/       (RTL 镜像位图)
│   ├── drawable-ldrtl-xxxhdpi/ (RTL 镜像 xxxhdpi 位图)
│   ├── drawable-night/       (2 个 XML + 7 个 .webp)
│   ├── drawable-night-xxxhdpi/ (2 个 PNG)
│   ├── drawable-watch/       (Wear OS 位图)
│   ├── drawable-xhdpi/       (中分辨率位图)
│   ├── drawable-xxhdpi/      (28 个 .9.png)
│   ├── drawable-xxxhdpi/     (82 个 位图: 72 PNG + 9 WebP + 1 .9.png)
│   ├── interpolator/         (13 个插值器 XML)
│   ├── layout/               (~150+ 布局 XML)
│   ├── layout-land/          (横屏布局)
│   ├── layout-watch/         (手表布局)
│   ├── raw/                  (12 个 Lottie JSON + 1 个 .ogg)
│   ├── raw-night/            (4 个 Lottie JSON 夜间变体)
│   ├── values/               (12 个核心值文件)
│   ├── values-*/             (100+ 语言本地化)
│   ├── values-h*/values-w*/values-sw*/values-land/ (配置限定符值)
│   └── xml/                  (9 个配置文件)
└── sources/                  (270+ Java 反编译源码目录)
subscreencenter.apk           (原始 APK)
```

---

## 一、图片文件 (~150+ 个)

### 1.1 Assets 图片 (3 个 PNG)

| 文件 | 完整路径 |
|------|---------|
| env-blur-3.png | `resources\assets\images\env-blur-3.png` |
| noise.png | `resources\assets\images\noise.png` |
| xiaoai-light.png | `resources\assets\images\xiaoai-light.png` |

### 1.2 drawable/ 位图 (3 个)

| 文件 | 格式 |
|------|------|
| smart_assistant_demo.webp  | WebP |
| miuix_appcompat_window_bg_navigation_dark.9.png  | 9-Patch PNG |
| miuix_appcompat_window_bg_navigation_light.9.png  | 9-Patch PNG |

### 1.3 drawable-xxxhdpi/ (81 个位图)

**PNG (72 个)**

| 文件 |
|------|
| abc_btn_check_to_on_mtrl_000.png |
| abc_btn_check_to_on_mtrl_015.png |
| abc_btn_radio_to_on_mtrl_000.png |
| abc_btn_radio_to_on_mtrl_015.png |
| abc_btn_switch_to_on_mtrl_00001.9.png |
| abc_btn_switch_to_on_mtrl_00012.9.png |
| abc_scrubber_control_to_pressed_mtrl_000.png |
| abc_scrubber_control_to_pressed_mtrl_005.png |
| abc_spinner_mtrl_am_alpha.9.png |
| abc_switch_track_mtrl_alpha.9.png |
| abc_tab_indicator_mtrl_alpha.9.png |
| abc_text_select_handle_left_mtrl.png |
| abc_text_select_handle_right_mtrl.png |
| icon_mask.png |
| ic_corp_icon_xspace_1x1.png |
| ic_corp_icon_xspace_single.png |
| miuix_appcompat_action_bar_stack_bg_light.9.png |
| miuix_appcompat_action_button_main_new_normal_light.png |
| miuix_appcompat_action_button_main_new_pressed_light.png |
| miuix_appcompat_action_mode_title_button_bg_* (8 个 .9.png) |
| miuix_appcompat_action_mode_title_default_button_bg_* (8 个 .9.png) |
| miuix_appcompat_btn_bg_rect_* (4 个 .9.png) |
| miuix_appcompat_dropdown_indicator_down_n.png |
| miuix_appcompat_dropdown_indicator_down_p.png |
| miuix_appcompat_expander_* (8 个 .9.png) |
| miuix_appcompat_list_popup_* (16 个 .9.png) |
| miuix_appcompat_list_small_item_* (8 个 .9.png) |
| miuix_appcompat_ratingbar_star_* (6 个 PNG) |

**WebP (9 个)**

| 文件 |
|------|
| miuix_appcompat_text_select_handle_left_dark.webp |
| miuix_appcompat_text_select_handle_left_light.webp |
| miuix_appcompat_text_select_handle_left_mtrl_alpha.webp |
| miuix_appcompat_text_select_handle_middle_dark.webp |
| miuix_appcompat_text_select_handle_middle_light.webp |
| miuix_appcompat_text_select_handle_middle_mtrl_alpha.webp |
| miuix_appcompat_text_select_handle_right_dark.webp |
| miuix_appcompat_text_select_handle_right_light.webp |
| miuix_appcompat_text_select_handle_right_mtrl_alpha.webp |

### 1.4 drawable-xxhdpi/ (28 个 PNG)

| 文件 |
|------|
| abc_ab_share_pack_mtrl_alpha.9.png |
| abc_cab_background_top_mtrl_alpha.9.png |
| abc_ic_commit_search_api_mtrl_alpha.png |
| abc_list_divider_mtrl_alpha.9.png |
| abc_list_focused_holo.9.png |
| abc_list_longpressed_holo.9.png |
| abc_list_pressed_holo_dark.9.png |
| abc_list_pressed_holo_light.9.png |
| abc_list_selector_disabled_holo_dark.9.png |
| abc_list_selector_disabled_holo_light.9.png |
| abc_menu_hardkey_panel_mtrl_mult.9.png |
| abc_popup_background_mtrl_mult.9.png |
| abc_scrubber_control_off_mtrl_alpha.png |
| abc_scrubber_primary_mtrl_alpha.9.png |
| abc_scrubber_track_mtrl_alpha.9.png |
| abc_textfield_activated_mtrl_alpha.9.png |
| abc_textfield_default_mtrl_alpha.9.png |
| abc_textfield_search_activated_mtrl_alpha.9.png |
| abc_textfield_search_default_mtrl_alpha.9.png |
| abc_text_select_handle_middle_mtrl.png |
| miuix_appcompat_action_bar_bg_navigation_light.9.png |
| miuix_appcompat_action_mode_bg_navigation_dark.9.png |
| miuix_appcompat_action_mode_bg_navigation_light.9.png |
| miuix_appcompat_auto_complete_text_input_background.9.png |
| miuix_appcompat_auto_complete_text_popup_background.9.png |
| miuix_appcompat_sliding_btn_slider_shadow.png |
| miuix_appcompat_text_cursor_dark.9.png |
| miuix_appcompat_text_cursor_light.9.png |

### 1.5 drawable-night/ WebP (7 个)

| 文件 |
|------|
| guide_camera_icon.webp |
| guide_pin_demo.webp |
| guide_pin_icon.webp |
| guide_screen_on_off_icon.webp |
| guide_smart_assistant_icon.webp |
| guide_wallpaper_icon.webp |

### 1.6 drawable-night-xxxhdpi/ (2 个 PNG)

| 文件 |
|------|
| miuix_appcompat_dropdown_indicator_down_n.png |
| miuix_appcompat_dropdown_indicator_down_p.png |

### 1.7 其他密度目录

| 目录 | 说明 |
|------|------|
| `drawable-hdpi/` | 低分辨率位图 |
| `drawable-xhdpi/` | 中分辨率位图 |
| `drawable-ldrtl/` | RTL 布局镜像位图 |
| `drawable-ldrtl-xxxhdpi/` | RTL xxxhdpi 镜像位图 |
| `drawable-watch/` | Wear OS 专用位图 |

---

## 二、动效文件 (~155+ 个)

### 2.1 Lottie 动画 JSON (16 个)

**res/raw/ (12 个)**

| 文件 | 用途说明 |
|------|---------|
| `gesture_double_click.json` | 双击手势 |
| `guide_assistant_deactivate.json` | 助手停用引导 |
| `guide_assistant_switch.json` | 助手切换引导 |
| `guide_camera_animation.json` | 相机引导动画 |
| `guide_done.json` | 完成引导 |
| `guide_left_tail.json` | 左拖尾引导 |
| `guide_long_press.json` | 长按引导 |
| `guide_main_panel_animation.json` | 主面板引导动画 |
| `guide_screen_on_off_animation.json` | 屏显开关引导动画 |
| `guide_smart_assistant_animation.json` | 智能助手引导动画 |
| `guide_swipe_left.json` | 左滑引导 |
| `guide_swipe_right.json` | 右滑引导 |

**res/raw-night/ (4 个夜间变体)**

| 文件 |
|------|
| `guide_camera_animation.json` |
| `guide_main_panel_animation.json` |
| `guide_screen_on_off_animation.json` |
| `guide_smart_assistant_animation.json` |

### 2.2 PAG 动画 (2 个)

| 文件 | 路径 |
|------|------|
| pin_show_pandora.pag | `resources\assets\pin_show_pandora.pag` |
| pin_show_popsicle.pag | `resources\assets\pin_show_popsicle.pag` |

### 2.3 anim/ 传统动画 (87 个 XML)

| 分类 | 文件 |
|------|------|
| **ABC 通用动画** (6) | abc_grow_fade_in_from_bottom, abc_popup_enter/exit, abc_shrink_fade_out_from_bottom, abc_tooltip_enter/exit |
| **缓动动画** (8) | accelerate_quart, accelerate_sextic, decelerate_12_degree, decelerate_cubic, decelerate_quart, decelerate_sextic, decelerate_square |
| **Action Bar 动画** (4) | action_bar_fade_in/out, action_menu_in, action_menu_item_in |
| **复选框动画** (12) | btn_checkbox_to_checked_* (6), btn_checkbox_to_unchecked_* (6) |
| **单选按钮动画** (8) | btn_radio_to_off_mtrl_* (4), btn_radio_to_on_mtrl_* (4) |
| **Design 动画** (2) | design_bottom_sheet_slide_in/out |
| **对话框动画** (6) | dialog_anim_noanim, dialog_anim_pop_in/out_center, dialog_anim_slide_in/out_bottom* |
| **弹出窗口动画** (2) | drop_down_popup_enter/exit |
| **碎片动画** (1) | fragment_fast_out_extra_slow_in |
| **沉浸菜单动画** (18) | immersion_menu_enter/exit_* (各9个变体) |
| **加载指示器** (4) | linear_indeterminate_line1_head/tail_interpolator, line2_head/tail_interpolator |
| **Material 3 动画** (6) | m3_bottom_sheet_slide_in/out, m3_side_sheet_enter/exit_* |
| **MIUIX 浮动窗口** (16) | miuix_appcompat_floating_window_* |
| **MTRL 动画** (4) | mtrl_bottom_sheet_slide_in/out, mtrl_card_lowers_interpolator |
| **弹簧物理** (1) | spring_phy_default |

### 2.4 animator/ 属性动画 (35 个 XML)

| 分类 | 文件 |
|------|------|
| **应用动画** (1) | anim_connecting |
| **Chevron 动画** (2) | chevron_checked_unchecked, chevron_unchecked_checked |
| **Design/Fragment 动画** (8) | design_appbar_state_list_animator, design_fab_hide/show_motion_spec, fragment_close/enter/exit/fade_enter/fade_exit/open_enter/open_exit |
| **Material 3 动画** (14) | m3_appbar_state_list_animator, m3_btn_elevated/state_list_anim, m3_card_elevated/state_list_anim, m3_chip/elevated_chip_state_list_anim, m3_extended_fab_change_size_collapse/expand_motion_spec, m3_extended_fab_hide/show_motion_spec, m3_extended_fab_state_list_animator, m3_fab_state_list_animator, m3_split_button_chevron_* (3) |
| **MTRL 动画** (8) | mtrl_btn_state_list_anim, mtrl_btn_unelevated_state_list_anim, mtrl_card_state_list_anim, mtrl_chip_state_list_anim, mtrl_extended_fab_state_list_animator, mtrl_fab_hide/show_motion_spec |

### 2.5 interpolator/ 插值器 (13 个 XML)

| 文件 |
|------|
| btn_checkbox_checked_mtrl_animation_interpolator_0.xml |
| btn_checkbox_checked_mtrl_animation_interpolator_1.xml |
| btn_checkbox_unchecked_mtrl_animation_interpolator_0.xml |
| btn_checkbox_unchecked_mtrl_animation_interpolator_1.xml |
| btn_radio_to_off_mtrl_animation_interpolator_0.xml |
| btn_radio_to_on_mtrl_animation_interpolator_0.xml |
| fast_out_slow_in.xml |
| m3_sys_motion_easing_emphasized.xml |
| m3_sys_motion_easing_standard.xml |
| mtrl_fast_out_linear_in.xml |
| mtrl_fast_out_slow_in.xml |
| mtrl_linear.xml |
| mtrl_linear_out_slow_in.xml |

---

## 三、图标 / 启动器资源 (10+)

### 3.1 位图图标 (drawable-xxxhdpi/)

| 文件 | 说明 |
|------|------|
| ic_corp_icon_xspace_1x1.png | 企业版启动器图标 (1x1) |
| ic_corp_icon_xspace_single.png | 企业版启动器图标 (单层) |
| icon_mask.png | 图标遮罩 |

### 3.2 矢量图标 (drawable/ XML)

| 文件 | 说明 |
|------|------|
| pin.xml | Pin 图标 |
| pin_message_delete.xml | Pin 消息删除 |
| pin_message_icon.xml | Pin 消息 |
| settings_focus_mode.xml | 专注模式设置 |
| settings_mihome_camera.xml | 米家相机设置 |
| settings_stealth_mode.xml | 隐身模式设置 |
| settings_stock.xml | 股票设置 |
| setting_music.xml | 音乐设置 |
| shooting.xml | 拍照 |
| travel_assistant.xml | 旅行助手 |
| miuix_ic_omit.xml | MIUI 省略号 |
| miuix_ic_omit_selected.xml | MIUI 省略号 (选中态) |

> 注: 未发现传统 `mipmap/` 启动器图标目录，启动器图标可能通过 `ic_corp_icon_xspace_*` 动态处理。

---

## 四、布局文件 (~150+)

### 4.1 核心业务布局

| 文件 | 说明 |
|------|------|
| main_panel.xml | 主副屏面板 |
| subscreen_launcher.xml | 副屏启动器 (关键布局) |
| smart_assistant_panel.xml | 智能助手面板 |
| notification_panel.xml | 通知面板 |
| notification_preference_layout.xml | 通知偏好 |
| layout_aod_guide.xml | 息屏显示引导 |
| layout_assistant_gesture_guide.xml | 助手手势引导 |
| layout_camera_guide.xml | 相机引导 |
| layout_complete_panel.xml | 完成面板 |
| layout_filter_tab_view.xml | 筛选标签页 v1 |
| layout_filter_tab_view2.xml | 筛选标签页 v2 |
| layout_gesture_guide.xml | 手势引导 |
| layout_guide_activity.xml | 引导 Activity |
| layout_guide_comment_preference.xml | 引导评论偏好 |
| layout_guide_detail_setting.xml | 引导详情设置 |
| layout_guide_main_setting.xml | 引导主设置 |
| layout_guide_preference.xml | 引导偏好 |
| layout_notification_comment_preference.xml | 通知评论偏好 |
| layout_notification_setting.xml | 通知设置 |
| layout_pin_delete_confirm.xml | Pin 删除确认 |
| layout_pin_image.xml | Pin 图片 |
| layout_pin_message.xml | Pin 消息 |
| layout_pin_message_content.xml | Pin 消息内容 |
| pre_camera.xml | 预相机 |
| service_assistant_setting.xml | 服务助手设置 |
| face_authentication.xml | 面部认证 |
| expand_button.xml | 展开按钮 |
| illustration_preference_layout.xml | 插图偏好 |
| image_frame.xml | 图片框 |
| template_message_large.xml | 大模板消息 |
| template_message_normal.xml | 普通模板消息 |

### 4.2 支持库布局

| 库 | 数量 | 示例 |
|----|------|------|
| **abc (AppCompat)** | ~22 | action bar, alert dialog, search view, select dialog |
| **design** | ~4 | menu item, navigation, text input |
| **m3 (Material 3)** | ~1 | auto complete simple item |
| **material** | ~13 | chips, clock, time picker, radial view |
| **miuix_appcompat** | ~60+ | action bar, action sheet, alert dialog, date/time picker, dropdown, floating window, spinner, progress dialog 等 |
| **miuix_preference** | ~35+ | 偏好设置类别、复选、连接控件、对话框、分隔线、灵活布局、画廊、列表、导航、单选、滑动条、开关、文字 等 |
| **miuix_sbl** | ~6 | 简单指示器、触发/布局/加载/跟踪进度 |
| **miuix_stretchable_widget** | ~2 | 可拉伸控件状态 |
| **mtrl** | ~15 | alert dialog, auto complete, calendar, picker |
| **notification** | ~5 | action, template custom/icon/chronometer/time |
| **preference** | ~19 | 标准 Android 偏好设置布局 |
| **select_dialog** | ~3 | 选择对话框 |
| **support** | ~1 | simple spinner dropdown item |

---

## 五、Drawable XML 文件 (~350+)

### 5.1 应用专用 Drawable

| 文件 | 类型 |
|------|------|
| arrow.xml | 箭头 |
| illustration.xml | 插图 |
| notification_settings.xml | 通知设置 |
| pin.xml | Pin 图标 (Vector) |
| pin_message_delete.xml | Pin 删除 (Vector) |
| pin_message_icon.xml | Pin 消息图标 (Vector) |
| settings_focus_mode.xml | 专注模式 (Vector) |
| settings_mihome_camera.xml | 米家相机 (Vector) |
| settings_stealth_mode.xml | 隐身模式 (Vector) |
| settings_stock.xml | 股票 (Vector) |
| setting_music.xml | 音乐 (Vector) |
| shooting.xml | 拍照 (Vector) |
| travel_assistant.xml | 旅行助手 (Vector) |
| navigation_empty_icon.xml | 空白导航图标 |

### 5.2 动画向量 Drawable (AVD)

| 文件 |
|------|
| _avd_hide_password__0/1/2_res_0x7f080000-002.xml (隐藏密码动画) |
| _avd_show_password__0/1/2_res_0x7f080003-005.xml (显示密码动画) |
| _m3_avd_hide_password__0/1/2_res_0x7f080006-008.xml (M3 隐藏密码) |
| _m3_avd_show_password__0/1/2_res_0x7f080009-00b.xml (M3 显示密码) |
| _miuix_action_icon_favorite_* (12 个收藏动画状态) |
| _miuix_action_icon_unfavorite_* (12 个取消收藏动画状态) |
| _miuix_appcompat_btn_checkbox_* (8 个复选框动画) |
| _miuix_appcompat_btn_radio_* (8 个单选按钮动画) |
| _miuix_preference_btn_radio_arrow_* (4 个偏好单选箭头) |
| _miuix_preference_ic_connecting_translation__0 |
| _mtrl_checkbox_button_* (多个复选框状态) |
| _mtrl_switch_thumb_* (多个开关滑块状态) |
| _pin__0/1_res |
| _settings_* / _setting_music_* / _travel_assistant_* |

### 5.3 MIUIX AppCompat UI Drawable (~150+)

涵盖: 按钮背景、边框、复选框、单选按钮、下拉、展开器、列表项、菜单、弹出窗口、进度条、评分星、滚动条、下拉选择器、开关、标签页、文字光标、文字手柄、工具提示、窗口背景 等。

### 5.4 Material Design Drawable (~40+)

涵盖: 复选框、对话框背景、下拉箭头、取消、勾选、错误、不确定进度、弹出菜单背景、开关滑块/轨道、标签指示器 等。

---

## 六、字体文件 (1 个)

| 文件 | 路径 | 说明 |
|------|------|------|
| misymbol_vf.ttf | `resources\assets\fonts\misymbol_vf.ttf` | 小米 MiSymbol 可变字体 |

---

## 七、3D 模型 (3 个)

| 文件 | 路径 | 说明 |
|------|------|------|
| card-edge-mesh.glb | `resources\assets\models\card-edge-mesh.glb` | 卡片边缘网格 |
| card-mesh-rounded.glb | `resources\assets\models\card-mesh-rounded.glb` | 圆角卡片网格 |
| user-image-mesh.glb | `resources\assets\models\user-image-mesh.glb` | 用户图片网格 |

---

## 八、着色器 (18 个 Vulkan .spv)

| 文件 | 类型 |
|------|------|
| card_mesh.frag.spv | 卡片网格 (片段) |
| card_mesh.vert.spv | 卡片网格 (顶点) |
| composition.frag.spv | 合成 (片段) |
| composition.vert.spv | 合成 (顶点) |
| edge_bloom.frag.spv | 边缘泛光 (片段) |
| edge_bloom.vert.spv | 边缘泛光 (顶点) |
| edge_center.frag.spv | 边缘中心 (片段) |
| edge_center.vert.spv | 边缘中心 (顶点) |
| edge_color.frag.spv | 边缘颜色 (片段) |
| edge_color.vert.spv | 边缘颜色 (顶点) |
| edge_mipmap.frag.spv | 边缘 Mipmap (片段) |
| edge_mipmap.vert.spv | 边缘 Mipmap (顶点) |
| round_center.frag.spv | 圆角中心 (片段) |
| round_center.vert.spv | 圆角中心 (顶点) |
| round_image.frag.spv | 圆角图片 (片段) |
| round_image.vert.spv | 圆角图片 (顶点) |
| round_mipmap.frag.spv | 圆角 Mipmap (片段) |
| round_mipmap.vert.spv | 圆角 Mipmap (顶点) |

---

## 九、智能助手卡片图标 (11 个)

| 文件 |
|------|
| alarm |
| car_hailing |
| ev |
| food_delivery |
| miHomeCamera |
| music |
| phone |
| privacy |
| sports_schedule |
| stock |
| timer |

路径: `resources\assets\smart_assistant\`

---

## 十、原生库 .so (5 个)

| 文件 | 说明 |
|------|------|
| libbackpinengine.so | 后置 Pin 引擎 |
| libmglnative2.so | MGL 原生渲染 |
| libmievent.so | MI 事件处理 |
| libMiMainColor.so | MI 主色提取 |
| libmve.so | MVE 视频/图像引擎 |

路径: `resources\lib\arm64-v8a\`

---

## 十一、音频文件 (1 个)

| 文件 | 路径 |
|------|------|
| number_picker_value_change.ogg | `resources\res\raw\number_picker_value_change.ogg` |

---

## 十二、颜色 / 值 XML (~350+)

### 12.1 res/values/ 核心文件 (12 个)

| 文件 | 内容 |
|------|------|
| arrays.xml | 数组资源 |
| attrs.xml | 自定义属性 |
| bools.xml | 布尔标志 |
| colors.xml | 颜色定义 |
| dimens.xml | 尺寸值 |
| drawables.xml | 可绘制对象引用 |
| fractions.xml | 分数值 |
| integers.xml | 整数值 |
| plurals.xml | 复数字符串 |
| public.xml | 资源 ID/公开声明 |
| strings.xml | 字符串资源 |
| styles.xml | 主题 & 样式定义 |

### 12.2 res/color/ (200+ 颜色状态列表)

| 分类 | 数量 | 说明 |
|------|------|------|
| **abc_** | ~10 | AppCompat 颜色 |
| **m3_** | ~40+ | Material 3 组件颜色 |
| **material_** | ~30+ | Material 组件颜色 |
| **miuix_appcompat_** | ~80+ | MIUIX 组件颜色 |
| **miuix_color_fg_common_state_** | 2 | 前景色通用状态 |
| **miuix_default_card_** | 4 | 默认卡片颜色 |
| **miuix_preference_** | ~20+ | 偏好设置颜色 |
| **miuix_recyclerview_** | 2 | RecyclerView 颜色 |
| **mtrl_** | ~30+ | Material 颜色 |
| **switch_thumb_** | 2 | 开关滑块颜色 |

### 12.3 res/color-night/ (4 个)

| 文件 |
|------|
| material_timepicker_button_stroke.xml |
| material_timepicker_clockface.xml |
| material_timepicker_modebutton_tint.xml |
| miuix_appcompat_arrow_popup_background_color.xml |

### 12.4 语言本地化 (100+ 区域)

涵盖: af, am, ar, as, az, be, bg, bn, bs, ca, cs, da, de, el, en (AU/CA/GB/IN/XC), es (US), et, eu, fa, fi, fr (CA), gl, gu, ha, hi, hr, hu, hy, in, is, it, iw, ja, ka, kk, km, kn, ko, ky, lo, lt, lv, mk, ml, mn, mr, ms, mt, my, nb, ne, nl, no, om, or, pa, pl, pt (BR/PT), ro, ru, si, sk, sl, sq, sr, sv, sw, ta, te, th, tl, tr, ug, uk, ur, uz, vi, zh (CN/HK/TW), zu

### 12.5 屏幕尺寸/配置限定值

涵盖: h320dp-port, h360dp-land, h480dp, h550dp-port, h720dp, sw345dp, sw360dp, sw600dp, sw645dp, sw676dp, sw679dp, sw696dp, sw711dp, w320dp-land, w360dp-port, w400dp-port, w600dp-land, land, port, night, watch, ldrtl, large, xlarge, hdpi, xhdpi, xxhdpi, xxxhdpi, anydpi

---

## 十三、配置 / 清单文件 (~100+)

### 13.1 AndroidManifest.xml
路径: `resources\AndroidManifest.xml`

### 13.2 res/xml/ (9 个)

| 文件 | 说明 |
|------|------|
| backup_rules.xml | Android 备份规则 |
| data_extraction_rules.xml | Android 数据提取规则 |
| default_log_paths.xml | 默认日志路径 |
| log_paths.xml | 日志路径配置 |
| m3_button_group_child_size_change.xml | M3 按钮组尺寸变化 |
| m3_split_button_inner_corner_size_state_list.xml | M3 分离按钮配置 |
| sub_screen_app_settings.xml | **子屏应用设置偏好** |
| sub_screen_guide_settings.xml | **子屏引导设置偏好** |
| sub_screen_notification_settings.xml | **子屏通知设置偏好** |

### 13.3 META-INF/ (86 个)

- CERT.RSA, CERT.SF, MANIFEST.MF (签名文件)
- 80+ `*.version` 文件 (AndroidX, Material, KotlinX, MIUIX 库版本信息)
- version-control-info.textproto
- gradle app-metadata.properties

---

## 汇总

| 类别 | 数量 |
|------|------|
| **图片文件** (PNG/WebP/.9.png) | ~150+ |
| **动画文件** (anim + animator + interpolator) | 135 |
| **Lottie 动画 JSON** | 16 |
| **PAG 动画** | 2 |
| **图标资源** | ~10+ |
| **布局 XML** | ~150+ |
| **Drawable XML** (shape/vector/selector/AVD) | ~350+ |
| **字体** (.ttf) | 1 |
| **3D 模型** (.glb) | 3 |
| **Vulkan 着色器** (.spv) | 18 |
| **智能助手图标数据** | 11 |
| **原生库** (.so) | 5 |
| **音频** (.ogg) | 1 |
| **颜色/值 XML** | ~350+ |
| **配置/清单文件** | ~100+ |
| **总计** | **~1,300+** |

> 注: 以上统计均来自 `resources/` 目录。`sources/` 目录为反编译 Java 源码 (270+ 目录)，未计入资源统计。
