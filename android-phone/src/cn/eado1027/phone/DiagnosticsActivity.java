package cn.eado1027.phone;

import android.app.*;
import android.content.Intent;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public final class DiagnosticsActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private List<JSONObject> rows=Collections.emptyList();
    private ListView list;
    private TextView summary;
    private Button export;
    private String category=DiagnosticJournal.AREAS[0];
    private int generation;
    private String version;
    private static final int SAVE=701, INK=0xff19283d, BLUE=0xff245fd4, MUTED=0xff536478;
    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private TextView text(String s,int size,int color) {
        TextView v=new TextView(this); v.setText(s); v.setTextSize(size); v.setTextColor(color);
        v.setPadding(dp(6),dp(5),dp(6),dp(5)); return v;
    }
    private Button button(LinearLayout row,String s,Runnable action) {
        Button b=new Button(this,null,android.R.attr.borderlessButtonStyle); b.setText(s);
        b.setTextSize(15); b.setTextColor(BLUE); b.setOnClickListener(v->action.run());
        b.setPadding(0,0,0,0); b.setMinWidth(0);
        row.addView(b,new LinearLayout.LayoutParams(0,dp(50),1)); return b;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        DiagnosticJournal.init(getNoBackupFilesDir());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        try {version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
        catch(Exception ignored){version="";}
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xfff2f5fa); root.setPadding(dp(14),dp(8),dp(14),dp(8));
        LinearLayout top=new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        button(top,"返回",this::finish);
        TextView title=text("诊断日志",20,INK); title.setGravity(Gravity.CENTER); title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title,new LinearLayout.LayoutParams(0,-2,2)); button(top,"刷新",()->load(false)); root.addView(top);
        HorizontalScrollView filters=new HorizontalScrollView(this); filters.setHorizontalScrollBarEnabled(false);
        RadioGroup group=new RadioGroup(this); group.setOrientation(LinearLayout.HORIZONTAL);
        category=state==null?category:state.getString("category",category);
        for(String item:DiagnosticJournal.AREAS) {
            RadioButton b=new RadioButton(this); b.setText(item); b.setTextSize(14); b.setId(View.generateViewId());
            b.setTextColor(INK); b.setPadding(0,0,dp(10),0); b.setMinHeight(dp(48)); group.addView(b);
            if(category.equals(item)) group.check(b.getId());
        }
        group.setOnCheckedChangeListener((g,id)->{category=((RadioButton)g.findViewById(id)).getText().toString(); load(false);});
        filters.addView(group); root.addView(filters);
        summary=text("",13,MUTED); root.addView(summary);
        list=new ListView(this); list.setDivider(null); list.setDividerHeight(dp(9)); list.setAdapter(adapter);
        root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout bar=new LinearLayout(this);
        button(bar,"清空全部",()->new AlertDialog.Builder(this).setTitle("清空全部诊断日志？")
            .setMessage("不会删除行程和云端操作记录。").setNegativeButton("取消",null)
            .setPositiveButton("清空",(d,i)->load(true)).show()).setTextColor(0xffb33b33);
        export=button(bar,"导出 TXT",()->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE,"1027EADO-"+category+"-"+System.currentTimeMillis()+".txt");
            try {startActivityForResult(i,SAVE);} catch (android.content.ActivityNotFoundException e){toast("没有可用的文件保存工具");}
        });
        root.addView(bar); setContentView(root); load(false);
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString("category",category);}
    private final BaseAdapter adapter=new BaseAdapter() {
        public int getCount(){return rows.size();}
        public Object getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View recycled,ViewGroup parent){
            LinearLayout card=(LinearLayout)recycled;
            if (card==null) {
                card=new LinearLayout(DiagnosticsActivity.this); card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(10),dp(9),dp(10),dp(9));
                GradientDrawable bg=new GradientDrawable(); bg.setCornerRadius(dp(16)); bg.setColor(Color.WHITE);
                card.setBackground(bg); card.addView(text("",13,MUTED)); card.addView(text("",16,INK));
                TextView body=text("",13,INK); body.setTypeface(Typeface.MONOSPACE); body.setBackgroundColor(0xfff3f6fa);
                body.setTextIsSelectable(true); card.addView(body);
            }
            JSONObject r=rows.get(i); TextView meta=(TextView)card.getChildAt(0);
            meta.setText(DiagnosticJournal.meta(r));
            String state=r.optString("state");
            meta.setTextColor(state.matches("失败|异常|超时|离线|中断")?0xffb33b33:"成功".equals(state)?0xff087756:MUTED);
            ((TextView)card.getChildAt(1)).setText(DiagnosticJournal.title(r));
            TextView body=(TextView)card.getChildAt(2); body.setText(r.optString("body",""));
            body.setVisibility(r.has("body")?View.VISIBLE:View.GONE);
            return card;
        }
    };
    private void load(boolean clear) {
        int request=++generation; String area=category; export.setEnabled(false);
        summary.setText("正在读取…");
        worker.execute(()->{
            try {
                List<JSONObject> result=DiagnosticJournal.read(area,clear);
                runOnUiThread(()->{
                    if(isDestroyed()||request!=generation)return;
                    rows=result; adapter.notifyDataSetChanged(); list.setSelection(0); export.setEnabled(!rows.isEmpty());
                    summary.setText(rows.isEmpty()?"暂无日志":area+" · "+rows.size()+" 条");
                });
            }catch(Exception e){runOnUiThread(()->{if(request==generation)summary.setText("日志读取或清理失败，请重试");});}
        });
    }
    @Override protected void onActivityResult(int request,int status,Intent data) {
        super.onActivityResult(request,status,data);
        if(request!=SAVE||status!=RESULT_OK||data==null||data.getData()==null)return;
        String area=category;
        List<JSONObject> current=rows;
        worker.execute(()->{
            try(OutputStream out=getContentResolver().openOutputStream(data.getData(),"wt")){
                if(out==null)throw new IOException();
                List<JSONObject> snapshot=current.isEmpty()?DiagnosticJournal.read(area,false):current;
                out.write(DiagnosticJournal.report(snapshot,version).getBytes(StandardCharsets.UTF_8));
            }catch(Exception e){toast("导出失败，请检查保存位置");return;}
            toast("诊断日志已导出");
        });
    }
    private void toast(String s){runOnUiThread(()->Toast.makeText(this,s,Toast.LENGTH_SHORT).show());}
    @Override protected void onDestroy(){worker.shutdown();super.onDestroy();}
}
