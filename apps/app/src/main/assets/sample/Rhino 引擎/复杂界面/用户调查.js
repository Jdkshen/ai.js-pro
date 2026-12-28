"ui";
"rhino";
ui.layout(
    <vertical>
        <text textSize="18sp" textColor="#000000" margin="20" textStyle="bold">
            关于 AI.js Pro 的用户调查
        </text>
        <ScrollView>
            <vertical>
                <text textSize="16sp" margin="8">1. 您的年龄是?</text>
                <input text="18" inputType="number" margin="0 16"/>
                <text textSize="16sp" margin="8">2. 您用过其他类似软件(脚本精灵，按键精灵等)吗?</text>
                <radiogroup margin="0 16">
                    <radio text="没有用过"/>
                    <radio text="用过"/>
                    <radio text="用过，感觉不好用"/>
                    <radio text="没有Root权限无法使用"/>
                </radiogroup>
                <text textSize="16sp" margin="8">3. 您使用 AI.js Pro 通常用于做什么?(多选)</text>
                <checkbox text="游戏辅助" marginLeft="16"/>
                <checkbox text="点赞" marginLeft="16"/>
                <checkbox text="日常生活工作辅助" marginLeft="16"/>
                <checkbox text="练习编程" marginLeft="16"/>
                <checkbox text="自动化测试" marginLeft="16"/>
                <linear>
                    <checkbox text="其他" marginLeft="16"/>
                    <input w="*" margin="0 16"/>
                </linear>
                <text textSize="16sp" margin="8">4. 您更喜欢哪种图标尺寸?</text>
                <radiogroup margin="0 16">
                    <radio/>
                    <img id="icon100" w="100" h="100" margin="0 16"/>
                    <radio/>
                    <img id="icon50" w="50" h="50" margin="0 16"/>
                </radiogroup>
                <text textSize="16sp" margin="8">5. 您是什么时候开始使用 AI.js Pro 的呢?</text>
                <datepicker margin="4 16" datePickerMode="spinner"/>
                <text textSize="16sp" margin="8">6. 您用过 AI.js Pro 的示例吗?</text>
                <webview id="webview" h="300" margin="0 16"/>
                <radiogroup marginLeft="16" marginTop="16">
                    <radio text="没有用过"/>
                    <radio text="用过"/>
                    <radio text="用过，感觉不好用"/>
                </radiogroup>
                <linear gravity="center">
                    <button margin="16">提交</button>
                    <button margin="16">放弃</button>
                </linear>
            </vertical>
        </ScrollView>
    </vertical>
)

// 使用本机资源，演示离线 WebView，不发送表单内容。
ui.icon100.setImageDrawable(context.getApplicationInfo().loadIcon(context.getPackageManager()));
ui.icon50.setImageDrawable(context.getApplicationInfo().loadIcon(context.getPackageManager()));
ui.webview.loadDataWithBaseURL(null,
    '<meta name="viewport" content="width=device-width"><body style="padding:12px;color:#174a48;background:#e5f4f2">' +
    '<h2>AI.js Pro 示例</h2><p>从首页的示例页选择引擎，打开脚本查看源码。长按运行按钮，在小窗里试用界面。</p>' +
    '<p>这是一份本地演示问卷，填写的内容不会上传。</p></body>', 'text/html', 'UTF-8', null);