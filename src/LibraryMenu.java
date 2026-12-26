package net.lumadsd.tv;

import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import net.lumadsd.tv.Catalog.Entry;

/** One-tap switching with separate controls for changing a saved source. */
final class LibraryMenu {
    final Main ui;
    final Catalog data;
    private final boolean fromStrip;
    LibraryMenu(Main ui,Catalog data){this(ui,data,false);}
    private LibraryMenu(Main ui,Catalog data,boolean fromStrip){
        this.ui=ui;this.data=data;this.fromStrip=fromStrip;
    }
    void manageFolder(Entry item){new LibraryMenu(ui,data,true).manage(item);}
    void addSmb(){edit(null);}

    private void show(AlertDialog dlg){
        dlg.show();
        dlg.getWindow().setLayout(ui.px(Main.PHONE?352:576),ViewGroup.LayoutParams.WRAP_CONTENT);
    }
    private LinearLayout form(){
        LinearLayout l=ui.line(true);
        l.setPadding(ui.px(16),ui.px(5),ui.px(16),ui.px(6));
        return l;
    }
    private ScrollView scroll(LinearLayout l){
        ScrollView s=new ScrollView(ui);s.addView(l);return s;
    }
    private void option(LinearLayout panel,String label,Runnable action){
        ui.gap(panel,6);
        ui.add(panel,ui.button(label,action),-1,45,0);
    }
    private void tile(LinearLayout panel,String name,String description,boolean active,Runnable action,Runnable manage){
        ui.gap(panel,7);
        LinearLayout row=ui.line(false);ui.add(panel,row,-1,64,0);
        LinearLayout tile=ui.line(true);tile.setPadding(ui.px(12),0,ui.px(8),0);
        TextView label=ui.text((active?"●  ":"")+name,16,active?Main.MINT:Main.PAPER);
        TextView sub=ui.text(description,12,Main.MUTED);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        ui.add(tile,label,-1,27,0);ui.add(tile,sub,-1,21,0);
        tile.setBackground(ui.bg(active?0xff23443f:0xff243441,0));
        tile.setFocusable(true);
        tile.setOnFocusChangeListener((v,f)->v.setBackground(ui.bg(active?0xff23443f:0xff243441,f?Main.PEACH:0)));
        tile.setOnClickListener(v->action.run());
        ui.add(row,tile,0,-1,1);
        if(manage!=null){ui.gap(row,6);ui.add(row,ui.button("管理",manage),58,-1,0);}
    }
    private String detail(Entry item){
        int count=data.folders(item).size();
        if(item.groupOnly())return count+" 个目录";
        return (count==0?"":count+" 个目录  ·  ")+item.description();
    }
    void open(){
        LinearLayout panel=form();
        AlertDialog dlg=new LumaDialog(ui).setTitle("音乐源").setView(scroll(panel))
            .setNeutralButton("扫描音乐库",(d,i)->ui.shelf.scanMenu())
            .setNegativeButton("关闭",null).create();
        LinearLayout tools=ui.line(false);ui.add(panel,tools,-1,46,0);
        ui.add(tools,ui.button("＋ SMB 音乐库",()->{dlg.dismiss();edit(null);}),0,-1,1);
        ui.gap(tools,8);
        ui.add(tools,ui.button("＋ 本地目录",()->{dlg.dismiss();ui.openLocal();}),0,-1,1);
        option(panel,"在线音乐  ·  自定义源与电台",()->{dlg.dismiss();ui.online.open();});
        if(data.active!=null&&!ui.loading&&ui.current!=null&&!ui.lib.shares(ui.dir)){
            Entry current=data.active;
            String folder=ui.dir;
            option(panel,"将当前目录添加到音乐库",()->{
                dlg.dismiss();
                String path=folder.isEmpty()?"":folder.substring(0,folder.length()-1);
                String label=ui.atRoot()?current.name:path.substring(path.lastIndexOf('/')+1);
                destination(current.pin(label,folder));
            });
        }
        ui.gap(panel,12);
        String note=data.entries.isEmpty()?"添加内网、外网或设备上的音乐目录":"选择音乐库切换，点「管理」修改或移除";
        ui.add(panel,ui.text(note,13,Main.MUTED),-1,26,0);
        for(Entry item:data.entries){
            if(item.shortcut())continue;
            tile(panel,item.name,detail(item),!ui.servers.open()&&item==data.owner(data.active),()->{
                dlg.dismiss();
                if(item.groupOnly()||!data.folders(item).isEmpty())folders(item);
                else ui.activate(item);
            },()->{dlg.dismiss();manage(item);});
        }
        show(dlg);
    }
    private void folders(Entry group){
        LinearLayout panel=form();
        AlertDialog dlg=new LumaDialog(ui).setTitle(group.name).setView(scroll(panel))
            .setNegativeButton("返回",(d,i)->open()).create();
        if(!group.groupOnly()){
            tile(panel,"继续浏览原位置",group.description(),data.active==group,
                ()->{dlg.dismiss();ui.activate(group);},()->{dlg.dismiss();manage(group);});
        }
        java.util.List<Entry> items=data.folders(group);
        ui.gap(panel,10);
        ui.add(panel,ui.text("已添加的目录  ·  "+items.size(),13,Main.MINT),-1,26,0);
        if(items.isEmpty()){
            TextView note=ui.text("请先浏览音乐目录，再点「音乐源」里的「将当前目录添加到音乐库」。",14,Main.MUTED);
            note.setSingleLine(false);ui.add(panel,note,-1,-2,0);
        }
        for(Entry item:items){
            tile(panel,item.name,item.description(),item==data.active,
                ()->{dlg.dismiss();ui.activate(item);},()->{dlg.dismiss();manage(item);});
        }
        show(dlg);
    }
    private void destination(Entry pin){
        LinearLayout panel=form();
        AlertDialog dlg=new LumaDialog(ui).setTitle("添加到哪个音乐库？").setView(scroll(panel))
            .setNegativeButton("取消",null).create();
        ui.add(panel,ui.text(pin.name,16,Main.MINT),-1,30,0);
        option(panel,"＋ 新建音乐库并添加",()->{
            dlg.dismiss();
            LinearLayout box=form();
            EditText name=ui.input(box,"音乐库名称","",false);
            AlertDialog create=new LumaDialog(ui).setTitle("新建音乐库").setView(box)
                .setNegativeButton("取消",null).setPositiveButton("创建并添加",null).create();
            show(create);
            create.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String label=name.getText().toString().trim();
                if(label.isEmpty()){name.setError("请填写名称");return;}
                if(!unique(name,label,null))return;
                create.dismiss();
                data.addFolder(new Entry(null,label,"","","","",""),pin);
                ui.sources.refresh();
                ui.message("已添加到「"+label+"」");
            });
        });
        for(Entry group:data.entries){
            if(group.shortcut())continue;
            boolean exists=group.sameLocation(pin)||data.folders(group).stream().anyMatch(pin::sameLocation);
            tile(panel,group.name,exists?"已包含此目录":detail(group),group==data.owner(data.active),()->{
                if(exists){ui.message("这个音乐库已经包含此目录");return;}
                dlg.dismiss();
                String label=pin.name;
                for(int n=2;used(label,group.id,null);n++)label=pin.name+" ("+n+")";
                data.addFolder(group,new Entry(null,label,pin.address,pin.user,pin.cipher,pin.root,pin.dir));
                ui.sources.refresh();
                ui.message("已添加到「"+group.name+"」");
            },null);
        }
        show(dlg);
    }
    private void backToList(Entry item){
        if(fromStrip&&ui.servers.open())return;
        if(item!=null&&item.shortcut())folders(data.owner(item));else open();
    }
    private void manage(Entry item){
        LinearLayout panel=form();
        AlertDialog dlg=new LumaDialog(ui).setTitle(item.name).setView(scroll(panel))
            .setNegativeButton("返回",(d,i)->backToList(item)).create();
        TextView info=ui.text(item.description(),13,Main.MINT);
        info.setSingleLine(false);info.setMaxLines(3);
        ui.add(panel,info,-1,-2,0);
        option(panel,item.local()||item.groupOnly()?"重命名":"编辑名称与连接",()->{dlg.dismiss();edit(item);});
        if(!item.groupOnly())option(panel,"打开根目录",()->{dlg.dismiss();ui.activate(item,item.root);});
        option(panel,item.shortcut()?"从库中移除目录":"移除音乐库",()->{dlg.dismiss();confirmRemoval(item);});
        show(dlg);
    }
    private void confirmRemoval(Entry item){
        java.util.List<Entry> removed=data.folders(item);
        String count=removed.isEmpty()?"":"和其中的 "+removed.size()+" 个目录配置";
        removed.add(item);
        boolean playing=removed.stream().anyMatch(ui::queued);
        new LumaDialog(ui).setTitle("移除「"+item.name+"」？")
            .setMessage("仅移除此设备上的记录"+count+"，保留所有原始文件。"+(playing?"此库的播放和队列会停止。":""))
            .setNegativeButton("取消",(d,i)->backToList(item)).setPositiveButton("移除",(d,i)->{
                boolean active=removed.contains(data.active);
                data.remove(item);
                for(Entry entry:removed)ui.shelf.forget(entry);
                if(active&&!ui.servers.open())ui.clearBrowser();
                else ui.sources.refresh();
                removed.stream().map(e->e.address).distinct().filter(a->a.startsWith("content://"))
                    .filter(a->data.entries.stream().noneMatch(e->e.address.equals(a))).forEach(a->{
                        try{ui.getContentResolver().releasePersistableUriPermission(Uri.parse(a),Intent.FLAG_GRANT_READ_URI_PERMISSION);}
                        catch(SecurityException ignored){}
                    });
                backToList(item);
            }).show();
    }
    private boolean used(String name,String parent,Entry before){
        return data.entries.stream().anyMatch(e->e!=before&&e.parent.equals(parent)&&e.name.equalsIgnoreCase(name));
    }
    private boolean unique(EditText input,String name,Entry before){
        if(!used(name,before==null?"":before.parent,before))return true;
        input.setError("名称已使用，请换一个");input.requestFocus();return false;
    }
    private void save(Entry before,Entry after,boolean open){
        boolean active=before!=null&&data.active==before;
        boolean connectionChanged=before!=null&&(!before.address.equals(after.address)||
            !before.user.equals(after.user)||!before.cipher.equals(after.cipher));
        data.save(before,after,open);
        if(connectionChanged){
            if(!before.address.equals(after.address)||!before.user.equals(after.user))ui.shelf.forget(before);
            else{
                ui.cancelWarm();
                if(ui.queued(before))ui.clearQueue();
            }
        }
        if(open)ui.activate(after);
        else{
            if(active&&connectionChanged&&!ui.servers.open()){data.select(null);ui.clearBrowser();}
            else {ui.showLibraryName();ui.sources.refresh();}
            backToList(after);
        }
    }
    void newNamed(Entry entry){
        nameDialog(null,entry);
    }
    private void nameDialog(Entry before,Entry value){
        LinearLayout box=form();
        EditText name=ui.input(box,value.shortcut()?"目录名称":"音乐库名称",value.name,false);
        name.selectAll();
        AlertDialog dlg=new LumaDialog(ui).setTitle(before==null?"添加音乐库":"重命名").setView(box)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        show(dlg);
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String label=name.getText().toString().trim();
            if(label.isEmpty()){name.setError("请填写名称");return;}
            if(!unique(name,label,before))return;
            if(before==null&&value.address.startsWith("content://")&&value.root.isEmpty()){
                try{
                    ui.getContentResolver().takePersistableUriPermission(Uri.parse(value.address),Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }catch(SecurityException e){ui.message("无法保存访问权限，请重新选择文件夹");return;}
            }
            dlg.dismiss();
            save(before,new Entry(value.id,label,value.address,value.user,value.cipher,value.root,value.dir),before==null);
        });
    }
    private void edit(Entry before){
        if(before!=null&&(before.local()||before.groupOnly())){nameDialog(before,before);return;}
        LinearLayout box=form();
        EditText name=ui.input(box,"名称，如 家中音乐、外出访问",before==null?"":before.name,false);
        EditText host=ui.input(box,"IP、主机名或 主机/共享名/目录",before==null?"":before.address,false);
        EditText user=ui.input(box,"用户名 · 访客留空",before==null?"":before.user,false);
        boolean saved=before!=null&&!before.cipher.isEmpty();
        EditText pass=ui.input(box,saved?"同一主机与账号留空保留原密码":"密码 · 仅在本机加密保存","",true);
        ui.add(box,ui.text("只填 IP 可浏览共享，支持 主机:端口",13,Main.MINT),-1,24,0);
        ui.add(box,ui.text("外出访问可填写 VPN 内可达的地址",13,Main.MUTED),-1,24,0);
        AlertDialog dlg=new LumaDialog(ui).setTitle(before==null?"添加 SMB 音乐库":before.shortcut()?"编辑 SMB 目录":"编辑 SMB 音乐库")
            .setView(scroll(box)).setNegativeButton("取消",(d,i)->backToList(before))
            .setNeutralButton("仅保存",null).setPositiveButton("保存并打开",null).create();
        show(dlg);
        for(int which:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL}){
            dlg.getButton(which).setOnClickListener(v->{
                String address=Library.normalize(host.getText().toString()),login=user.getText().toString().trim();
                String password=pass.getText().toString(),label=name.getText().toString().trim();
                if(!Library.validServer(Library.server(address))||address.equals("local")||
                    address.contains("/../")||address.endsWith("/..")){
                    host.setError("请填写正确的服务器 IP 或主机名");host.requestFocus();return;
                }
                if(label.isEmpty())label=address;
                if(!unique(name,label,before))return;
                String cipher;
                if(saved&&password.isEmpty()&&before.matches(address,login))cipher=before.cipher;
                else{
                    try{cipher=Library.crypt(password,true);}
                    catch(Exception e){ui.message("无法加密密码，未保存");return;}
                }
                String dir=before!=null&&address.equals(before.address)?before.dir:"";
                Entry entry=new Entry(before==null?null:before.id,label,address,login,cipher,"",dir);
                dlg.dismiss();
                save(before,entry,which==AlertDialog.BUTTON_POSITIVE);
            });
        }
    }
}
