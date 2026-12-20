package com.railrush.game

import android.content.Context
import android.graphics.*
import android.view.View

/** Recovered Subway Surfers artwork used by the in-run power HUD. */
class GraffitiTitle(context:Context):View(context){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{typeface=Typeface.create("sans-serif-condensed",Typeface.BOLD_ITALIC);textAlign=Paint.Align.CENTER}
    override fun onDraw(canvas:Canvas){super.onDraw(canvas);val w=width.toFloat();val h=height.toFloat();canvas.save();canvas.rotate(-7f,w*.5f,h*.5f);paint.textSize=w*.20f
        for((i,line)in listOf("SUBWAY","SURFERS").withIndex()){val y=h*.40f+i*paint.textSize*.86f;paint.shader=null;paint.style=Paint.Style.STROKE;paint.strokeJoin=Paint.Join.ROUND;paint.strokeWidth=w*.032f;paint.color=Color.rgb(43,61,96);canvas.drawText(line,w*.5f,y+5,paint);paint.strokeWidth=w*.012f;paint.color=Color.WHITE;canvas.drawText(line,w*.5f,y,paint);paint.style=Paint.Style.FILL;paint.shader=LinearGradient(0f,y-paint.textSize,0f,y,intArrayOf(Color.rgb(255,252,89),Color.rgb(255,211,35),Color.rgb(244,111,34)),null,Shader.TileMode.CLAMP);canvas.drawText(line,w*.5f,y,paint)};paint.shader=null;canvas.restore()}
}
class PowerMeters(context:Context):View(context){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val keys=arrayOf("magnet","jetpack","boots","multiplier","board")
    private val icons=arrayOf("Icon_Coin_Range_01_c63c3b4d.png","icon_jetpack_small_46bcde8f.png","Icon_Sneaker_ef84c3f7.png","Icon_ScoreMultiplier_d3f6f331.png","Icon_Board_0166b2a7.png")
    private val values=DoubleArray(5)
    private val durations=doubleArrayOf(12.0,10.0,12.0,12.0,20.0)
    private val bitmaps=ArrayList<Bitmap>()
    private var barBg:Bitmap?=null
    private var barFill:Bitmap?=null
    init{
        for(file in icons)bitmaps.add(context.assets.open("recovered/environment/sprites/$file").use{BitmapFactory.decodeStream(it)})
        barBg=context.assets.open("recovered/environment/sprites/bar_pointed_BG_85621054.png").use{BitmapFactory.decodeStream(it)}
        barFill=context.assets.open("recovered/environment/sprites/bar_pointed_Fill_74bee46c.png").use{BitmapFactory.decodeStream(it)}
    }
    fun update(powers:Map<String,Double>){for(i in keys.indices)values[i]=powers[keys[i]]?:0.0;invalidate()}
    override fun onDraw(c:Canvas){
        val density=resources.displayMetrics.density
        val pad=10*density;val gap=8*density;val cellW=(width-pad*2-gap)/2f;val rowH=39*density
        var slot=0
        for(i in keys.indices){
            if(values[i]<=0)continue
            val x=pad+(slot%2)*(cellW+gap);val y=height-(slot/2+1)*rowH;slot++
            val icon=bitmaps[i];val iconSize=31*density
            val dst=RectF(x,y+2*density,x+iconSize,y+iconSize+2*density)
            paint.alpha=255;c.drawBitmap(icon,null,dst,paint)
            val bx=x+iconSize+5*density;val by=y+8*density;val bw=cellW-iconSize-7*density;val bh=19*density
            barBg?.let{c.drawBitmap(it,null,RectF(bx,by,bx+bw,by+bh),paint)}
            val fraction=(values[i]/durations[i]).toFloat().coerceIn(0f,1f)
            if(fraction>0f)barFill?.let{c.save();c.clipRect(bx,by,bx+bw*fraction,by+bh);c.drawBitmap(it,null,RectF(bx,by,bx+bw,by+bh),paint);c.restore()}
        }
    }
}