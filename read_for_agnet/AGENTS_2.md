重要信息：

编译构建需显式指定JAVA HOME
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug --no-configuration-cache

adb目标设备为 ffe270c8 the Xiaomi 17 Pro，每次构建完成后安装即可，若设备离线则告知

若没有对应详细许可，严禁对github云端代码执行推送、修改、删除或写入等操作，github云端代码仅可只读

“仅做讨论”的含义为：此次对话不要对工作区文件实施修改，仅讨论或分析相关问题

read for agent的md文件均为只写模式记录，故历史设计或记录可能有误或与当前不符，应综合当前状态和功能，务实判断。

AGENTS_1 要求的校验仅在git commit前进行，日常开发仅需注意相关问题，但无需全量校验。

关于项目核心逻辑点，状态机 依照develop_v10_2.md为当前权威。
