package com.railrush.game

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Log
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

/** Native GLES renderer for byte-backed APK geometry and baked recovered skin clips. */
class RailRenderer(private val context:Context,private val engine:Engine):GLSurfaceView.Renderer {
    var skin="coral";var fireAura=false;var cashTrail=false;var onFrame:(()->Unit)?=null
    fun emit(name:String) {if(name=="coin"&&magnetWeight>0)magnetPulse=1f}
    private val manifest=JSONObject(context.assets.open("recovered/native/render.json").bufferedReader().use{it.readText()})
    private val data=context.assets.open("recovered/native/render.bin").use{it.readBytes()}.let{bytes->ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.LITTLE_ENDIAN).apply{put(bytes);rewind()}}
    private val textureIds=HashMap<String,Int>();private val prefabs=HashMap<String,List<Batch>>()
    private data class Batch(val buffer:Int,val count:Int,val texture:Int,val additive:Boolean,val tint:FloatArray)
    private data class CharacterMesh(val vertices:Int,val count:Int,val vbo:Int,val ebo:Int,val uv:FloatArray,val work:FloatBuffer)
    private val character=ArrayList<CharacterMesh>();private val outfits=HashMap<String,Int>()
    private val projection=FloatArray(16);private val view=FloatArray(16);private val vp=FloatArray(16);private val model=FloatArray(16);private val mvp=FloatArray(16)
    private var program=0;private var pos=0;private var uv=0;private var matrix=0;private var tintUniform=0;private var clock=0.0;private var last=0L;private var clipName="";private var clipStarted=0.0;private var previousClipName="";private var transitionStarted=0.0;private var wasAirborne=false;private var landingUntil=0.0;private var lastPlayerX=0.0;private var lastPoseClock=0.0;private var lateralLean=0f;private var lastRenderedLane=0;private var laneClipName="";private var laneClipUntil=0.0;private var wasBoardActive=false;private var boardIntroUntil=0.0
    private var magnetWeight=0f;private var magnetPulse=0f;private val magnetMount=FloatArray(3);private var trailVbo=0;private var whiteTexture=0
    private val lineWork=ByteBuffer.allocateDirect(8192*20).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var frameCount=0;private var perfStarted=0L
    private val scale=manifest.getDouble("unitScale").toFloat();private val segmentLength=180*scale
    private val camera=JSONObject(context.assets.open("config/gameplay.json").bufferedReader().use{it.readText()}).getJSONObject("camera")
    private fun bufferId():Int {val a=IntArray(1);glGenBuffers(1,a,0);return a[0]}
    private fun floats(offset:Int,count:Int):FloatBuffer {val b=data.duplicate().order(ByteOrder.LITTLE_ENDIAN);b.position(offset);b.limit(offset+count*4);return b.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()}
    private fun texture(path:String):Int=textureIds.getOrPut(path){val id=IntArray(1);glGenTextures(1,id,0);glBindTexture(GL_TEXTURE_2D,id[0]);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);val bitmap=context.assets.open(path).use{BitmapFactory.decodeStream(it)}?:error("Missing texture $path");GLUtils.texImage2D(GL_TEXTURE_2D,0,bitmap,0);bitmap.recycle();id[0]}
    private fun path(raw:String)="recovered/"+raw.removePrefix("../")
    private fun shader(type:Int,source:String):Int {val id=glCreateShader(type);glShaderSource(id,source);glCompileShader(id);val status=IntArray(1);glGetShaderiv(id,GL_COMPILE_STATUS,status,0);check(status[0]!=0){glGetShaderInfoLog(id)};return id}
    override fun onSurfaceCreated(gl:GL10?,config:EGLConfig?) {
        glClearColor(.72f,.86f,.96f,1f);glEnable(GL_DEPTH_TEST);glDisable(GL_CULL_FACE);textureIds.clear();prefabs.clear();character.clear();outfits.clear()
        program=glCreateProgram();glAttachShader(program,shader(GL_VERTEX_SHADER,"precision highp float; attribute vec3 p; attribute vec2 uv; uniform mat4 m; varying vec2 tex; varying float fog; void main(){gl_Position=m*vec4(p,1.0);gl_PointSize=3.0;tex=uv;fog=clamp((gl_Position.w-83.2)/82.0,0.0,1.0);}"));glAttachShader(program,shader(GL_FRAGMENT_SHADER,"precision mediump float; uniform sampler2D atlas; uniform vec4 tint; varying vec2 tex; varying float fog; void main(){vec4 c=texture2D(atlas,tex)*tint;if(c.a<0.05)discard;vec3 winter=mix(c.rgb,vec3(.82,.89,.96),0.18);gl_FragColor=vec4(mix(winter,vec3(.78,.86,.93),fog),c.a);}"));glLinkProgram(program);val status=IntArray(1);glGetProgramiv(program,GL_LINK_STATUS,status,0);check(status[0]!=0){glGetProgramInfoLog(program)}
        pos=glGetAttribLocation(program,"p");uv=glGetAttribLocation(program,"uv");matrix=glGetUniformLocation(program,"m");tintUniform=glGetUniformLocation(program,"tint");glUseProgram(program);glUniform1i(glGetUniformLocation(program,"atlas"),0)
        val environment=manifest.getJSONObject("environment")
        environment.keys().forEach {name->val batches=environment.getJSONObject(name).getJSONArray("batches");prefabs[name]=(0 until batches.length()).map{i->val b=batches.getJSONObject(i);val id=bufferId();glBindBuffer(GL_ARRAY_BUFFER,id);glBufferData(GL_ARRAY_BUFFER,b.getInt("bytes"),floats(b.getInt("offset"),b.getInt("bytes")/4),GL_STATIC_DRAW);Batch(id,b.getInt("vertices"),texture(path(b.getString("texture"))),b.optString("blend")=="add",FloatArray(4){b.getJSONArray("color").getDouble(it).toFloat()})}}
        val meshes=manifest.getJSONObject("character").getJSONArray("meshes")
        for(i in 0 until meshes.length()){val m=meshes.getJSONObject(i);val count=m.getInt("vertices");val uvArray=FloatArray(count*2);floats(m.getJSONObject("uv").getInt("offset"),count*2).get(uvArray);val e=m.getJSONObject("indices");val ebo=bufferId();glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,ebo);val slice=data.duplicate();slice.position(e.getInt("offset"));slice.limit(e.getInt("offset")+e.getInt("bytes"));glBufferData(GL_ELEMENT_ARRAY_BUFFER,e.getInt("bytes"),slice.slice(),GL_STATIC_DRAW);val vbo=bufferId();glBindBuffer(GL_ARRAY_BUFFER,vbo);glBufferData(GL_ARRAY_BUFFER,count*20,null,GL_DYNAMIC_DRAW);character.add(CharacterMesh(count,m.getInt("indexCount"),vbo,ebo,uvArray,ByteBuffer.allocateDirect(count*20).order(ByteOrder.nativeOrder()).asFloatBuffer()))}
        for((key,n)in listOf("coral" to 0,"mint" to 1,"violet" to 2))outfits[key]=texture("recovered/character/jake_outfit${n}_tex.png")
        trailVbo=bufferId();val white=IntArray(1);glGenTextures(1,white,0);whiteTexture=white[0];glBindTexture(GL_TEXTURE_2D,whiteTexture);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);val pixel=ByteBuffer.allocateDirect(4).put(byteArrayOf(-1,-1,-1,-1));pixel.rewind();glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,1,1,0,GL_RGBA,GL_UNSIGNED_BYTE,pixel)
        last=0;perfStarted=System.nanoTime();Log.i("RailRushRecovered","loaded ${prefabs.size} original prefabs, ${manifest.getJSONObject("character").getJSONObject("clips").length()} clips")
    }
    override fun onSurfaceChanged(gl:GL10?,w:Int,h:Int){glViewport(0,0,w,h);Matrix.perspectiveM(projection,0,if(w>h)48f else camera.getDouble("verticalFov").toFloat(),w.toFloat()/h,.1f,240f)}
    private fun transform(x:Float,y:Float,z:Float,sx:Float=1f,sy:Float=1f,sz:Float=1f,rotation:Float=0f,tilt:Float=0f){Matrix.setIdentityM(model,0);Matrix.translateM(model,0,x,y,z);if(rotation!=0f)Matrix.rotateM(model,0,rotation,0f,1f,0f);if(tilt!=0f)Matrix.rotateM(model,0,tilt,0f,0f,1f);Matrix.scaleM(model,0,sx,sy,sz);Matrix.multiplyMM(mvp,0,vp,0,model,0);glUniformMatrix4fv(matrix,1,false,mvp,0)}
    private fun bind(vbo:Int,texture:Int){glBindBuffer(GL_ARRAY_BUFFER,vbo);glVertexAttribPointer(pos,3,GL_FLOAT,false,20,0);glEnableVertexAttribArray(pos);glVertexAttribPointer(uv,2,GL_FLOAT,false,20,12);glEnableVertexAttribArray(uv);glBindTexture(GL_TEXTURE_2D,texture)}
    private fun draw(name:String,x:Float=0f,y:Float=0f,z:Float=0f,sx:Float=1f,sy:Float=1f,sz:Float=1f,rotation:Float=0f){transform(x,y,z,sx,sy,sz,rotation);for(b in prefabs[name].orEmpty()){if(b.additive){glEnable(GL_BLEND);glBlendFunc(GL_ONE,GL_ONE);glDepthMask(false)}else{glDisable(GL_BLEND);glDepthMask(true)};glUniform4fv(tintUniform,1,b.tint,0);bind(b.buffer,b.texture);glDrawArrays(GL_TRIANGLES,0,b.count)}}
    private fun entity(kind:String,x:Float,y:Float,z:Float,length:Float,size:Float=1f,turn:Float=(clock*110).toFloat()){
        val name=when(kind){"train"->when(abs((engine.distance-z).toInt())%3) {0->"IrelandSpring_Train_Static_1_Subway";1->"IrelandSpring_Train_Static_1_Standard";else->"IrelandSpring_Train_Static_1_Cargo"};"movingTrain"->"IrelandSpring_Train_Moving_3_Standard";"ramp"->"IrelandSpring_Train_Ramp";"barrier"->"IrelandSpring_blocker_jump";"overhead"->"IrelandSpring_blocker_roll";"coin"->"currency_coin";"magnet"->"powerups_coinMagnet";"boots"->"powerups_superSneakers";"multiplier"->"powerups_2xMultiplier";"jetpack"->"Jetpack_Prop";"board"->"board_default";else->return}
        val bounds=manifest.getJSONObject("environment").getJSONObject(name);val min=bounds.getJSONArray("min");val max=bounds.getJSONArray("max");val width=(max.getDouble(0)-min.getDouble(0)).toFloat();val height=(max.getDouble(1)-min.getDouble(1)).toFloat();val depth=(max.getDouble(2)-min.getDouble(2)).toFloat()
        if(kind in listOf("coin","magnet","boots","multiplier","jetpack","board")){val s=(if(kind=="coin").74f else 1.05f)*size/max(width,height);draw(name,x-(max.getDouble(0)+min.getDouble(0)).toFloat()*.5f*s,y-(max.getDouble(1)+min.getDouble(1)).toFloat()*.5f*s,z,s,s,s,turn)}
        else{val h=when(kind){"barrier"->1.05f;"overhead"->2.6f;else->3f};val len=when(kind){"train","movingTrain"->10f;"ramp"->7f;"overhead"->1.4f;else->.7f};val uniform=if(kind in listOf("train","movingTrain","ramp"))kotlin.math.min(h/height,len/depth)else h/height;val s=uniform.coerceIn(.05f,2f);draw(name,x-(max.getDouble(0)+min.getDouble(0)).toFloat()*.5f*s,y-min.getDouble(1).toFloat()*s,z-max.getDouble(2).toFloat()*s,s,s,s)}
    }
    private fun drawCharacter(menu:Boolean){
        val e=engine;if(menu){lastRenderedLane=e.lane;laneClipUntil=0.0;wasBoardActive=false};if(!menu&&e.mode==Mode.RUNNING){if(wasAirborne&&e.grounded)landingUntil=clock+.28;wasAirborne=!e.grounded};if(e.lane!=lastRenderedLane){laneClipName=if(e.lane>lastRenderedLane)"dodgeRight" else "dodgeLeft";laneClipUntil=clock+.42;lastRenderedLane=e.lane};val boardActive=e.powers.getValue("board")>0;if(boardActive&&!wasBoardActive)boardIntroUntil=clock+.46;wasBoardActive=boardActive;val name=when {menu->"Jake_Breathe";e.mode==Mode.COLLISION||e.mode==Mode.RESULTS->"death_lower";e.mode==Mode.STARTING->"RunNormal";boardActive&&clock<boardIntroUntil->"h_skate_on";boardActive&&e.roll>0->"h_roll";boardActive&&!e.grounded&&e.vy>2->"h_jump";boardActive&&!e.grounded->"h_hangtime";boardActive&&clock<landingUntil->"h_landing";boardActive&&clock<laneClipUntil->if(laneClipName=="dodgeLeft")"h_left" else "h_right";boardActive->"h_run";e.powers.getValue("jetpack")>0&&clock<laneClipUntil->if(laneClipName=="dodgeLeft")"Jetpack_changeLane_left" else "Jackpack_changeLane_Right";e.powers.getValue("jetpack")>0->"Jetpack_forward_2";e.roll>0->"roll";!e.grounded&&e.vy>2->"jump";!e.grounded->"hangtime";clock<landingUntil->"landing";clock<laneClipUntil->laneClipName;e.speed/e.tuning.initialSpeed>1.55->"RunFast";e.speed/e.tuning.initialSpeed<1.12->"RunSlow";else->"RunNormal"}
        if(name!=clipName){previousClipName=clipName;clipName=name;clipStarted=clock;transitionStarted=clock};val clip=manifest.getJSONObject("character").getJSONObject("clips").getJSONObject(name);val duration=clip.getDouble("duration");val loop=name in setOf("idlePaint","Jake_Breathe","RunSlow","RunNormal","RunFast","Jetpack_forward_2","hangtime","h_run","h_hangtime","h_roll");var time=clock-clipStarted;time=if(loop)time%duration else min(time,duration);val frame=time/duration*(clip.getInt("frames")-1);val a=frame.toInt();val b=min(a+1,clip.getInt("frames")-1);val u=(frame-a).toFloat();val previous=manifest.getJSONObject("character").getJSONObject("clips").optJSONObject(previousClipName);val blend=((clock-transitionStarted)/.28).coerceIn(0.0,1.0).let{(it*it*(3-2*it)).toFloat()};val previousFrame=if(previous!=null){val pd=previous.getDouble("duration");((clock-transitionStarted).coerceAtLeast(0.0)%pd)/pd*(previous.getInt("frames")-1)}else 0.0;val pa=previousFrame.toInt();val pb=if(previous!=null)min(pa+1,previous.getInt("frames")-1)else 0;val pu=(previousFrame-pa).toFloat()
        val posed=manifest.getJSONObject("character").getJSONObject("clips").optJSONObject(name+"__magnet")
        val mounts=clip.getJSONArray("magnetMount");val posedMounts=posed?.getJSONArray("magnetMount")
        for(axis in 0..2){val regular=mounts.getJSONArray(a).getDouble(axis)*(1-u)+mounts.getJSONArray(b).getDouble(axis)*u;val prior=if(previous!=null){val pm=previous.getJSONArray("magnetMount");pm.getJSONArray(pa).getDouble(axis)*(1-pu)+pm.getJSONArray(pb).getDouble(axis)*pu}else regular;val smooth=prior+(regular-prior)*blend;val raised=if(posedMounts!=null)posedMounts.getJSONArray(a).getDouble(axis)*(1-u)+posedMounts.getJSONArray(b).getDouble(axis)*u else smooth;magnetMount[axis]=(smooth+(raised-smooth)*magnetWeight).toFloat()}
        val poseDt=(clock-lastPoseClock).coerceIn(0.0,.05);val lateralSpeed=if(menu)0.0 else (e.x-lastPlayerX)/max(.001,poseDt);val desiredLean=if(menu)sin(clock*1.35).toFloat()*2.2f else (-lateralSpeed*1.25).coerceIn(-12.0,12.0).toFloat();lateralLean+=(desiredLean-lateralLean)*min(1.0,poseDt*10.0).toFloat();lastPlayerX=e.x;lastPoseClock=clock;glDisable(GL_BLEND);glDepthMask(true);glUniform4f(tintUniform,1f,1f,1f,1f);transform(e.x.toFloat()+if(menu).75f else 0f,e.y.toFloat(),0f,rotation=if(menu)157.08f else 0f,tilt=lateralLean)
        for((i,m)in character.withIndex()){val offset=clip.getJSONArray("meshes").getJSONObject(i).getInt("offset");val po=posed?.getJSONArray("meshes")?.getJSONObject(i)?.getInt("offset")?:0;m.work.clear();for(v in 0 until m.vertices){for(axis in 0..2){val va=data.getFloat(offset+(a*m.vertices*3+v*3+axis)*4);val vb=data.getFloat(offset+(b*m.vertices*3+v*3+axis)*4);var value=va+(vb-va)*u;if(previous!=null&&blend<1f){val prevMesh=previous.getJSONArray("meshes").getJSONObject(i);val prevOffset=prevMesh.getInt("offset");val pva=data.getFloat(prevOffset+(pa*m.vertices*3+v*3+axis)*4);val pvb=data.getFloat(prevOffset+(pb*m.vertices*3+v*3+axis)*4);val prior=pva+(pvb-pva)*pu;value=prior+(value-prior)*blend}
                    if(posed!=null&&magnetWeight>0){val pa=data.getFloat(po+(a*m.vertices*3+v*3+axis)*4);val pb=data.getFloat(po+(b*m.vertices*3+v*3+axis)*4);value+=(pa+(pb-pa)*u-value)*magnetWeight};m.work.put(value)};m.work.put(m.uv[v*2]).put(m.uv[v*2+1])};m.work.flip();glBindBuffer(GL_ARRAY_BUFFER,m.vbo);glBufferSubData(GL_ARRAY_BUFFER,0,m.vertices*20,m.work);bind(m.vbo,outfits[skin]?:outfits.getValue("coral"));glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,m.ebo);glDrawElements(GL_TRIANGLES,m.count,GL_UNSIGNED_SHORT,0)}
    }
    private fun flightPoint(f:CoinFlight,elapsed:Double,target:FloatArray):FloatArray {
        val t=(elapsed/f.duration).coerceIn(0.0,1.0);val u=t*t*(3-2*t);val arc=sin(PI*u)
        return floatArrayOf((f.x+(target[0]-f.x)*u+arc*sign(f.x-target[0])*.22).toFloat(),(f.y+(target[1]-f.y)*u+arc*.85).toFloat(),(f.z+(target[2]-f.z)*u).toFloat())
    }
    private fun line(points:List<FloatArray>,alpha:Float,ribbon:Boolean=false,tint:FloatArray?=null){
        val vertices=if(ribbon)points.flatMapIndexed{i,p->val other=points[if(i==points.lastIndex)i-1 else i+1];val dx=p[0]-other[0];val dy=p[1]-other[1];val dz=p[2]-other[2];val px=dy-dz*.5f;val py= -dx;val pz=dx*.5f;val factor=.04f*(1-i.toFloat()/points.size)/max(.0001f,sqrt(px*px+py*py+pz*pz));listOf(floatArrayOf(p[0]+px*factor,p[1]+py*factor,p[2]+pz*factor),floatArrayOf(p[0]-px*factor,p[1]-py*factor,p[2]-pz*factor))}else points
        lineWork.clear();vertices.forEach{p->lineWork.put(p[0]).put(p[1]).put(p[2]).put(0f).put(0f)};lineWork.flip()
        transform(0f,0f,0f);glEnable(GL_BLEND);glBlendFunc(GL_SRC_ALPHA,GL_ONE);glDepthMask(false);val color=tint?:floatArrayOf(1f,.91f,.56f,alpha);glUniform4fv(tintUniform,1,color,0);glBindBuffer(GL_ARRAY_BUFFER,trailVbo);glBufferData(GL_ARRAY_BUFFER,vertices.size*20,lineWork,GL_DYNAMIC_DRAW);bind(trailVbo,whiteTexture);glLineWidth(2f);glDrawArrays(if(ribbon)GL_TRIANGLE_STRIP else GL_LINE_STRIP,0,vertices.size);glDepthMask(true)
    }
    private fun drawWinterScenery(distance:Double){
        fun tri(x1:Float,y1:Float,x2:Float,y2:Float,x3:Float,y3:Float,z:Float){
            lineWork.put(x1).put(y1).put(z).put(0f).put(0f)
            lineWork.put(x2).put(y2).put(z).put(0f).put(0f)
            lineWork.put(x3).put(y3).put(z).put(0f).put(0f)
        }
        fun pass(color:FloatArray,build:()->Unit){
            lineWork.clear();build();val count=lineWork.position()/5;lineWork.flip()
            if(count==0)return
            transform(0f,0f,0f);glDisable(GL_BLEND);glDepthMask(true);glUniform4fv(tintUniform,1,color,0)
            glBindBuffer(GL_ARRAY_BUFFER,trailVbo);glBufferData(GL_ARRAY_BUFFER,count*20,lineWork,GL_DYNAMIC_DRAW)
            bind(trailVbo,whiteTexture);glDrawArrays(GL_TRIANGLES,0,count)
        }
        val offset=(distance%72.0).toFloat()
        pass(floatArrayOf(.075f,.34f,.25f,1f)){
            for(i in 0..7){val z=-7f-i*9f+offset;for(side in intArrayOf(-1,1)){val x=side*5.45f;val h=2.15f+(i%3)*.22f
                tri(x-.72f,.25f,x+.72f,.25f,x,h,z)
                tri(x-.58f,.78f,x+.58f,.78f,x,h*.88f,z)
                tri(x-.42f,1.28f,x+.42f,1.28f,x,h*.72f,z)
            }}
        }
        pass(floatArrayOf(.91f,.96f,1f,.96f)){
            for(i in 0..7){val z=-7f-i*9f+offset;for(side in intArrayOf(-1,1)){val x=side*5.45f;val h=2.15f+(i%3)*.22f
                tri(x-.72f,.25f,x,.25f,x+.72f,.25f,z+.015f)
                tri(x-.58f,.78f,x,h*.88f,x+.58f,.78f,z+.015f)
                tri(x-.42f,1.28f,x,h*.72f,x+.42f,1.28f,z+.015f)
            }}
        }
        pass(floatArrayOf(.36f,.20f,.10f,1f)){
            for(i in 0..7){val z=-7f-i*9f+offset;for(side in intArrayOf(-1,1)){val x=side*5.45f
                tri(x-.10f,.05f,x+.10f,.05f,x+.10f,.52f,z+.03f)
                tri(x-.10f,.05f,x+.10f,.52f,x-.10f,.52f,z+.03f)
            }}
        }
    }
    private fun drawWinterVillage(distance:Double){
        fun tri(x1:Float,y1:Float,x2:Float,y2:Float,x3:Float,y3:Float,z:Float){lineWork.put(x1).put(y1).put(z).put(0f).put(0f);lineWork.put(x2).put(y2).put(z).put(0f).put(0f);lineWork.put(x3).put(y3).put(z).put(0f).put(0f)}
        fun pass(color:FloatArray,build:()->Unit){lineWork.clear();build();val n=lineWork.position()/5;lineWork.flip();if(n==0)return;transform(0f,0f,0f);glDisable(GL_BLEND);glDepthMask(true);glUniform4fv(tintUniform,1,color,0);glBindBuffer(GL_ARRAY_BUFFER,trailVbo);glBufferData(GL_ARRAY_BUFFER,n*20,lineWork,GL_DYNAMIC_DRAW);bind(trailVbo,whiteTexture);glDrawArrays(GL_TRIANGLES,0,n)}
        val offset=(distance%84.0).toFloat()
        pass(floatArrayOf(.42f,.57f,.72f,1f)){for(i in 0..5)for(side in intArrayOf(-1,1)){val x=side*8.6f;val z=-13f-i*14f+offset;val w=1.15f+(i%2)*.28f;val h=2.15f+(i%3)*.35f
            tri(x-w,0f,x+w,0f,x+w,h,z);tri(x-w,0f,x+w,h,x-w,h,z)}}
        pass(floatArrayOf(.78f,.88f,.96f,1f)){for(i in 0..5)for(side in intArrayOf(-1,1)){val x=side*8.6f;val z=-13f-i*14f+offset;val w=1.35f+(i%2)*.28f;val h=2.15f+(i%3)*.35f
            tri(x-w,h,x,h+.95f,x+w,h,z)}}
        pass(floatArrayOf(.16f,.31f,.43f,1f)){for(i in 0..5)for(side in intArrayOf(-1,1)){val x=side*8.6f;val z=-13f-i*14f+offset;val w=1.15f+(i%2)*.28f;val h=2.15f+(i%3)*.35f
            for(row in 0..1)for(col in intArrayOf(-1,1)){val wx=x+col*.48f;val wy=.72f+row*.72f;val a=wx-.19f;val b=wx+.19f
                tri(a,wy,b,wy,b,wy+.34f,z+.025f);tri(a,wy,b,wy+.34f,a,wy+.34f,z+.025f)}
            tri(x-.22f,0f,x+.22f,0f,x+.22f,.72f,z+.03f);tri(x-.22f,0f,x+.22f,.72f,x-.22f,.72f,z+.03f)}}
        pass(floatArrayOf(.72f,.12f,.16f,1f)){for(i in 0..5)for(side in intArrayOf(-1,1)){val x=side*6.45f;val z=-10f-i*14f+offset;val y=.12f;val w=.34f;val h=.42f
            tri(x-w,y,x+w,y,x+w,y+h,z);tri(x-w,y,x+w,y+h,x-w,y+h,z)}}
        pass(floatArrayOf(1f,.78f,.20f,1f)){for(i in 0..5)for(side in intArrayOf(-1,1)){val x=side*6.45f;val z=-10f-i*14f+offset;val y=.12f;val w=.34f;val h=.42f
            tri(x-.055f,y,x+.055f,y,x+.055f,y+h,z-.012f);tri(x-.055f,y,x+.055f,y+h,x-.055f,y+h,z-.012f)
            tri(x-w,y+h-.09f,x+w,y+h-.09f,x+w,y+h-.04f,z-.013f);tri(x-w,y+h-.09f,x+w,y+h-.04f,x-w,y+h-.04f,z-.013f)}}
        pass(floatArrayOf(.98f,.84f,.39f,1f)){for(i in 0..5)for(side in intArrayOf(-1,1)){val x=side*6.45f;val z=-10f-i*14f+offset;for(b in 0..2){val bx=x+(b-1)*.19f;tri(bx-.035f,1.9f,bx+.035f,1.9f,bx+.035f,1.97f,z);tri(bx-.035f,1.9f,bx+.035f,1.97f,bx-.035f,1.97f,z)}}}
    }
    private fun drawMoneyBackpack(playerX:Float,playerY:Float,menu:Boolean){
        fun tri(x1:Float,y1:Float,z1:Float,x2:Float,y2:Float,z2:Float,x3:Float,y3:Float,z3:Float){lineWork.put(x1).put(y1).put(z1).put(0f).put(0f);lineWork.put(x2).put(y2).put(z2).put(0f).put(0f);lineWork.put(x3).put(y3).put(z3).put(0f).put(0f)}
        fun quad(x:Float,y:Float,z:Float,w:Float,h:Float,tilt:Float=0f){val x1=x-w;val x2=x+w;val y1=y-h;val y2=y+h;tri(x1,y1,z,x2,y1,z,x2,y2,z);tri(x1,y1,z,x2,y2,z,x1,y2,z)}
        lineWork.clear()
        val bob=if(menu)sin(clock*1.7).toFloat()*.025f else sin(clock*6).toFloat()*.035f
        val x=playerX+.34f;val y=playerY+.98f+bob;val z=.34f
        quad(x,y,z,.27f,.34f)
        quad(x,y+.31f,z+.015f,.18f,.08f)
        quad(x-.30f,y,z-.015f,.045f,.29f)
        quad(x+.30f,y,z-.015f,.045f,.29f)
        val n=lineWork.position()/5;lineWork.flip();transform(0f,0f,0f);glDisable(GL_BLEND);glDepthMask(true);glUniform4f(tintUniform,.12f,.34f,.23f,1f);glBindBuffer(GL_ARRAY_BUFFER,trailVbo);glBufferData(GL_ARRAY_BUFFER,n*20,lineWork,GL_DYNAMIC_DRAW);bind(trailVbo,whiteTexture);glDrawArrays(GL_TRIANGLES,0,n)
        for(i in 0..2){lineWork.clear();val phase=clock*2.7+i*2.1;val bx=x+sin(phase).toFloat()*.42f;val by=y+.35f+abs(sin(phase*.8)).toFloat()*.28f;val bz=z-.12f-i*.035f;val rot=sin(phase).toFloat()*.12f;val w=.15f;val h=.095f
            tri(bx-w+rot,by-h,bz,bx+w+rot,by-h,bz,bx+w-rot,by+h,bz);tri(bx-w+rot,by-h,bz,bx+w-rot,by+h,bz,bx-w-rot,by+h,bz)
            val count=lineWork.position()/5;lineWork.flip();transform(0f,0f,0f);glDisable(GL_BLEND);glUniform4f(tintUniform,.36f,.83f,.48f,1f);glBindBuffer(GL_ARRAY_BUFFER,trailVbo);glBufferData(GL_ARRAY_BUFFER,count*20,lineWork,GL_DYNAMIC_DRAW);bind(trailVbo,whiteTexture);glDrawArrays(GL_TRIANGLES,0,count)
            lineWork.clear();tri(bx-.045f+rot,by-.012f,bz-.002f,bx+.045f+rot,by-.012f,bz-.002f,bx+.045f-rot,by+.012f,bz-.002f);tri(bx-.045f+rot,by-.012f,bz-.002f,bx+.045f-rot,by+.012f,bz-.002f,bx-.045f-rot,by+.012f,bz-.002f);val glyph=lineWork.position()/5;lineWork.flip();glUniform4f(tintUniform,.08f,.35f,.17f,1f);glBindBuffer(GL_ARRAY_BUFFER,trailVbo);glBufferData(GL_ARRAY_BUFFER,glyph*20,lineWork,GL_DYNAMIC_DRAW);bind(trailVbo,whiteTexture);glDrawArrays(GL_TRIANGLES,0,glyph)
        }
    }
    private fun drawSnow(playerX:Float){
        val count=42
        lineWork.clear()
        for(i in 0 until count){
            val seed=i.toFloat()
            val fall=((clock*(.55+((i*17)%11)*.035)+seed*.173)%1.0).toFloat()
            val x=playerX+(((i*37)%29)-14)*.48f+sin((clock*.35+seed)*1.7).toFloat()*.16f
            val y=7.2f-fall*7.0f
            val z=3.0f-((i*19)%37)*.62f
            lineWork.put(x).put(y).put(z).put(0f).put(0f)
        }
        lineWork.flip()
        transform(0f,0f,0f)
        glEnable(GL_BLEND);glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);glDepthMask(false)
        glUniform4f(tintUniform,.91f,.97f,1f,.88f)
        glBindBuffer(GL_ARRAY_BUFFER,trailVbo);glBufferData(GL_ARRAY_BUFFER,count*20,lineWork,GL_DYNAMIC_DRAW)
        bind(trailVbo,whiteTexture);glPointSize(3f);glDrawArrays(GL_POINTS,0,count)
        glDepthMask(true);glDisable(GL_BLEND)
    }
    override fun onDrawFrame(gl:GL10?){val now=System.nanoTime();val dt=if(last==0L)0.0 else min(.05,(now-last)/1e9);last=now;synchronized(engine){engine.frame(dt);val e=engine;val menu=e.mode==Mode.MENU;val animating=e.mode==Mode.RUNNING||e.mode==Mode.COLLISION
        val holding=!menu&&e.mode!=Mode.STARTING&&(e.powers.getValue("magnet")>0||e.entities.any{!it.used&&it.attraction!=null})
        if(menu||e.mode==Mode.STARTING)magnetWeight=0f else if(animating)magnetWeight=(magnetWeight+(if(holding)1f else -1f)*dt.toFloat()*5).coerceIn(0f,1f)
        if(animating)magnetPulse=max(0f,magnetPulse-dt.toFloat()*4)
        if(menu||e.mode==Mode.RUNNING||e.mode==Mode.STARTING||e.mode==Mode.COLLISION)clock+=dt;glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT);glUseProgram(program);glActiveTexture(GL_TEXTURE0);val lift=e.y*(if(e.powers.getValue("jetpack")>0||e.y>3).82 else .12)
        if(menu)Matrix.setLookAtM(view,0,4.8f,3.5f,5.8f,-.7f,2.1f,0f,0f,1f,0f)else Matrix.setLookAtM(view,0,(e.x*.75).toFloat(),(camera.getDouble("y")+lift).toFloat(),camera.getDouble("z").toFloat(),(e.x*.55).toFloat(),(camera.getDouble("lookY")+lift).toFloat(),camera.getDouble("lookZ").toFloat(),0f,1f,0f);Matrix.multiplyMM(vp,0,projection,0,view,0)
        for(i in 0..7){val z=((e.distance+i*segmentLength)%(8*segmentLength)-7*segmentLength).toFloat();for(lane in -1..1)draw("track_4",lane*e.tuning.laneWidth.toFloat(),0f,z);val level=listOf("high","med","low","med")[i%4];val variant=if(level=="low")1 else i%3+1;for(side in listOf("left","right"))draw("IrelandSpring_${level}_0${variant}_$side",z=z)}
        if(menu)draw("IrelandSpring_Train_Start",x=-e.tuning.laneWidth.toFloat(),z=3f)
        for(item in e.entities)if(!item.used&&item.attraction==null){val z=(e.distance-item.z+item.movement).toFloat();if(z in -200f..20f)entity(item.kind,item.lane*e.tuning.laneWidth.toFloat(),item.y.toFloat(),z,item.length.toFloat())}
        if(e.powers.getValue("board")>0)draw("board_default",e.x.toFloat(),e.y.toFloat()-.1f,0f,rotation=90f)
        if(!menu&&e.powers.getValue("jetpack")>0){val flicker=sin(clock*17).toFloat()*.045f;draw("Jetpack_Prop",e.x.toFloat(),e.y.toFloat()+.9f+sin(clock*6).toFloat()*.045f,.25f,.6f,.6f,.6f,sin(clock*2.5).toFloat()*2.5f);line((0..6).map{i->floatArrayOf(e.x.toFloat()+sin(clock*15+i*.8).toFloat()*(.035f+i*.008f),e.y.toFloat()+.72f-i*.13f+flicker,.28f+i*.045f)},.78f,true)}
        drawCharacter(menu)
        drawWinterScenery(e.distance)
        drawWinterVillage(e.distance)
        if(cashTrail)drawMoneyBackpack(if(menu)0f else e.x.toFloat(),e.y.toFloat(),menu)
        drawSnow(if(menu)0f else e.x.toFloat())
        if(fireAura&&!menu&&animating){
            for(ring in 0..2){val radius=.34f+ring*.16f+sin(clock*8+ring).toFloat()*.035f;line((0..32).map{i->val a=i*2*PI/32;floatArrayOf(e.x.toFloat()+cos(a).toFloat()*radius,.10f+ring*.025f,sin(a).toFloat()*radius)},.62f,true,floatArrayOf(1f,.22f+ring*.12f,.025f,.72f))}
            for(i in 0..5){val a=clock*4+i*PI/3;val x=e.x.toFloat()+cos(a).toFloat()*.34f;val z=sin(a).toFloat()*.34f;line(listOf(floatArrayOf(x,.12f,z),floatArrayOf(x+sin(clock*9+i).toFloat()*.035f,.25f+abs(sin(clock*6+i)).toFloat()*.22f,z)),.7f,false,floatArrayOf(1f,.32f,.035f,.75f))}
        }
        if(cashTrail&&!menu&&animating){for(i in 0..2){val phase=clock*5+i*2.1;val x=e.x.toFloat()+sin(phase).toFloat()*.28f;val y=.35f+abs(sin(phase*.7)).toFloat()*.32f;entity("coin",x,y,1.15f+i*.32f,0f,.24f,(clock*520+i*90).toFloat())}}
        val mount=floatArrayOf(e.x.toFloat()+magnetMount[0],e.y.toFloat()+magnetMount[1],magnetMount[2]);val target=mount.copyOf();target[1]+=.23f
        if(magnetWeight>.01f){entity("magnet",mount[0],mount[1],mount[2],0f,.74f,-7f);val radius=.49f*(1+sin(clock*7).toFloat()*.08f+magnetPulse*.32f);line((0..48).map{i->val angle=i*2*PI/48;floatArrayOf(mount[0]+cos(angle).toFloat()*radius,mount[1]+sin(angle).toFloat()*radius,mount[2]-.04f)},.15f+magnetPulse*.6f)}
        for(item in e.entities)if(!item.used){val f=item.attraction?:continue;val point=flightPoint(f,f.elapsed,target);val u=(f.elapsed/f.duration).coerceIn(0.0,1.0);entity("coin",point[0],point[1],point[2],0f,(1-.72*u.pow(8)).toFloat(),(clock*1000).toFloat());line((0..8).map{i->flightPoint(f,max(0.0,f.elapsed-i*.012),target)},min(1.0,f.elapsed*12).toFloat()*.65f,true)}
        val error=glGetError();if(error!=GL_NO_ERROR)Log.e("RailRushRecovered","GL error $error")
        frameCount++;if(now-perfStarted>5_000_000_000){Log.i("RailRushRecovered","fps=${frameCount*1e9/(now-perfStarted)} animation=$clipName");frameCount=0;perfStarted=now}}
        onFrame?.invoke()
    }
}
