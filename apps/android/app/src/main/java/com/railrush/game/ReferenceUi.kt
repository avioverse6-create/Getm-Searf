package com.railrush.game

import android.content.Context
import android.graphics.*
import android.view.View

/** Runtime meters composed from the recovered Subway Surfers sprite atlas. */
class GraffitiTitle(context:Context):View(context){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{typeface=Typeface.create("sans-serif-condensed",Typeface.BOLD_ITALIC);textAlign=Paint.Align.CENTER}
    override fun onDraw(canvas:Canvas){super.onDraw(canvas);val w=width.toFloat();val h=height.toFloat();canvas.save();canvas.rotate(-7f,w*.5f,h*.5f);paint.textSize=w*.20f
        for((i,line)in listOf("SUBWAY","SURFERS").withIndex()){val y=h*.40f+i*paint.textSize*.86f;paint.shader=null;paint.style=Paint.Style.STROKE;paint.strokeJoin=Paint.Join.ROUND;paint.strokeWidth=w*.032f;paint.color=Color.rgb(43,61,96);canvas.drawText(line,w*.5f,y+5,paint);paint.strokeWidth=w*.012f;paint.color=Color.WHITE;canvas.drawText(line,w*.5f,y,paint);paint.style=Paint.Style.FILL;paint.shader=LinearGradient(0f,y-paint.textSize,0f,y,intArrayOf(Color.rgb(255,252,89),Color.rgb(255,211,35),Color.rgb(244,111,34)),null,Shader.TileMode.CLAMP);canvas.drawText(line,w*.5f,y,paint)};paint.shader=null;canvas.restore()}
}
class PowerMeters(context:Context):View(context){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val appContext=context.applicationContext
    private val values=DoubleArray(5)
    private val keys=arrayOf("magnet","jetpack","boots","multiplier","board")
    private val durations=doubleArrayOf(12.0,10.0,12.0,12.0,20.0)
    private fun sprite(name:String):Bitmap?=try{appContext.assets.open("recovered/environment/sprites/$name").use{BitmapFactory.decodeStream(it)}}catch(_:Exception){null}
    private val icons=arrayOf(
        sprite("Icon_Coin_Range_01_c63c3b4d.png"),
        sprite("icon_jetpack_small_46bcde8f.png"),
        sprite("Icon_Sneaker_ef84c3f7.png"),
        sprite("Icon_ScoreMultiplier_d3f6f331.png"),
        sprite("Icon_Upgrades_Hoverboard_c301f0fe.png")
    )
    private val bar=sprite("bar_pointed_BG_85621054.png")
    private val fill=sprite("bar_pointed_Fill_74bee46c.png")
    fun update(powers:Map<String,Double>){for(i in keys.indices)values[i]=powers[keys[i]]?:0.0;invalidate()}
    override fun onDraw(c:Canvas){
        val density=resources.displayMetrics.density
        val pad=10*density;val gap=9*density;val col=(width-pad*2-gap)/2;val row=42*density
        var slot=0
        for(i in keys.indices){
            if(values[i]<=0)continue
            val x=pad+(slot%2)*(col+gap);val y=height-(slot/2+1)*row;slot++
            val icon=icons[i]
            if(icon!=null)c.drawBitmap(icon,null,RectF(x,y+3*density,x+32*density,y+35*density),paint)
            val bx=x+37*density;val by=y+8*density;val bw=col-42*density;val bh=19*density
            if(bar!=null)c.drawBitmap(bar,null,RectF(bx,by,bx+bw,by+bh),paint)
            val ratio=(values[i]/durations[i]).toFloat().coerceIn(0f,1f)
            if(fill!=null&&ratio>0)c.drawBitmap(fill,null,RectF(bx,by,bx+bw*ratio,by+bh),paint)
        }
    }
}
