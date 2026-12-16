package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** Shared by the phone and MCP. All changes stay in the Studio draft. */
final class StudioPatternSample {
    private StudioPatternSample() {}

    static JSONObject create() {
        JSONObject row = obj("type","card","width",320,"height",68,"radius",16,"background","#FFFFFF",
                "children",new JSONArray()
                .put(obj("id","name","type","text","x",18,"y",9,"width",234,"height",26,
                        "size",17,"bold",true,"text","{{title}}","color","#18243F"))
                .put(obj("id","detail","type","text","x",18,"y",35,"width",242,"height",24,
                        "size",13,"text","{{note}}","color","#546683"))
                .put(obj("id","next","type","text","x",272,"y",10,"width",38,"height",48,
                        "size",24,"text","›","color","$brand","align","center")));
        JSONArray data = new JSONArray()
                .put(obj("title","通勤","note","清晨出发 · 28 首"))
                .put(obj("title","专注","note","沉浸工作 · 16 首"))
                .put(obj("title","夜航","note","安静放松 · 32 首"));
        JSONObject home = page("home","收藏",new JSONArray()
                .put(obj("id","header","type","card","x",20,"y",22,"width",320,"height",112,
                        "radius",22,"background","linear-gradient(110deg,#23396B,#4853B2)",
                        "children",new JSONArray()
                        .put(obj("id","heading","type","text","x",20,"y",16,"width",190,"height",40,
                                "text","我的收藏","size",24,"bold",true,"color","#FFFFFF"))
                        .put(obj("id","summary","type","text","x",20,"y",58,"width",206,"height",30,
                                "text","轻触歌单，查看选择","size",14,"color","#E3EAFF"))
                        .put(obj("id","cover","type","group","x",228,"y",20,"width",72,"height",72,
                                "backgroundImage","ic_launcher","backgroundScale","contain","children",new JSONArray()))))
                .put(obj("id","mix","symbol","playlist","x",20,"y",154,
                        "repeat",obj("gap",12,"data",data),
                        "action",obj("type","setText","target","summary","value","已选择 · {{title}}")))
                .put(obj("id","open","type","button","x",20,"y",414,"width",320,"height",52,
                        "text","编辑偏好","radius",16,"background","$brand","action",obj("type","page","target","prefs"))));
        JSONObject prefs = page("prefs","偏好",new JSONArray()
                .put(obj("id","back","type","button","x",20,"y",18,"width",108,"height",48,"text","‹  返回",
                        "color","$brand","background","#FFFFFF","radius",16,"action",obj("type","page","target","home")))
                .put(obj("id","picked","symbol","playlist","props",obj("title","每日推荐","note","来自你的收藏"),
                        "x",20,"y",88))
                .put(obj("id","nickname","type","input","x",20,"y",182,"width",320,"height",56,
                        "text","歌单名称","value","我的歌单","background","#FFFFFF","padding",12))
                .put(obj("id","shuffle","type","switch","x",20,"y",254,"width",320,"height",54,
                        "text","随机播放","checked",false))
                .put(obj("id","volume","type","slider","x",20,"y",334,"width",320,"height",52,"value",36)));
        return obj("version",2,"theme",obj("brand","#4255C5"),"symbols",obj("playlist",row),
                "pages",new JSONArray().put(home).put(prefs));
    }
    private static JSONObject page(String id,String name,JSONArray children) {
        return obj("id",id,"name",name,"width",360,"height",520,"background","#F1F4FC",
                "scroll",false,"children",children);
    }
}
