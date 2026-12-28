package com.jdkshen.aijspro.ui.main.market

import android.app.Activity
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.stardust.autojs.workground.WrapContentLinearLayoutManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import com.jdkshen.aijspro.R
import com.jdkshen.aijspro.network.TopicService
import com.jdkshen.aijspro.network.entity.topic.AppInfo
import com.jdkshen.aijspro.network.entity.topic.Post
import com.jdkshen.aijspro.network.entity.topic.Topic
import com.jdkshen.aijspro.ui.main.ViewPagerFragment
import com.jdkshen.aijspro.ui.widget.AvatarView
import org.joda.time.format.DateTimeFormat

class MarketFragment : ViewPagerFragment(ROTATION_GONE) {

    private val mTopics = ArrayList<Topic>()
    private lateinit var topicsView: RecyclerView
    private lateinit var swipeRefreshLayout: SwipeRefreshLayout

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_market, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        topicsView = view.findViewById(R.id.topicsView)
        swipeRefreshLayout = view.findViewById(R.id.swipeRefreshLayout)
        topicsView.layoutManager = WrapContentLinearLayoutManager(context)
        topicsView.adapter = Adapter()
        swipeRefreshLayout.setOnRefreshListener {
            refresh()
        }
        refresh()
    }

    private fun refresh() {
        GlobalScope.launch(Dispatchers.Main) {
            swipeRefreshLayout.isRefreshing = true
            try {
                val topics = TopicService.getScriptsTopics()
                mTopics.clear()
                mTopics.addAll(topics)
                topicsView.adapter!!.notifyDataSetChanged()
                swipeRefreshLayout.isRefreshing = false
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    override fun onBackPressed(activity: Activity): Boolean {
        return false
    }

    override fun onFabClick(fab: FloatingActionButton) {

    }

    inner class TopicViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        private lateinit var topic: Topic

        private val rootView: TextView = itemView.findViewById(R.id.root)
        private val titleView: TextView = itemView.findViewById(R.id.title)
        private val avatarView: AvatarView = itemView.findViewById(R.id.avatar)
        private val usernameView: TextView = itemView.findViewById(R.id.username)
        private val dateView: TextView = itemView.findViewById(R.id.date)
        private val upvoteView: ImageText = itemView.findViewById(R.id.upvote)
        private val downvoteView: ImageText = itemView.findViewById(R.id.downvote)
        private val downloadView: ImageText = itemView.findViewById(R.id.download)
        private val starView: ImageText = itemView.findViewById(R.id.star)

        init {
            upvoteView.setOnClickListener {

            }
            downvoteView.setOnClickListener {

            }
            starView.setOnClickListener {

            }
            downloadView.setOnClickListener {

            }
        }

        fun bind(topic: Topic) {
            this.topic = topic
            rootView.setText(if (topic.appInfo.permissions.contains(AppInfo.PERMISSION_ROOT)) {
                R.string.text_root
            } else {
                R.string.text_no_root
            })
            titleView.text = topic.title
            avatarView.setUser(topic.user)
            usernameView.text = topic.user.username
            dateView.text = DateTimeFormat.mediumDateTime().print(topic.timestamp.toLong())
            if (topic.mainPost != null) {
                bindMainPost(topic.mainPost)
            } else {
                fetchMainPost(topic)
            }
        }

        private fun fetchMainPost(topic: Topic) {
            GlobalScope.launch(Dispatchers.Main) {
                try {
                    val mainPost = TopicService.getMainPost(topic)
                    if (topic === this@TopicViewHolder.topic) {
                        bindMainPost(mainPost)
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        private fun bindMainPost(mainPost: Post) {
            context?.let { context ->
                upvoteView.text = if (mainPost.upvotes == 0L) {
                    context.getString(R.string.text_upvote)
                } else {
                    mainPost.upvotes.toString()
                }
                upvoteView.setColor(if (mainPost.upvoted) {
                    ContextCompat.getColor(context, R.color.market_button_selected)
                } else {
                    ContextCompat.getColor(context, R.color.market_button_unselected)
                })
                downvoteView.text = if (mainPost.downvotes == 0L) {
                    context.getString(R.string.text_downvote)
                } else {
                    mainPost.downvotes.toString()
                }
                downvoteView.setColor(if (mainPost.downvoted) {
                    ContextCompat.getColor(context, R.color.market_button_selected)
                } else {
                    ContextCompat.getColor(context, R.color.market_button_unselected)
                })
            }

        }

    }

    inner class Adapter : RecyclerView.Adapter<TopicViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TopicViewHolder {
            return TopicViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_topic, parent, false))
        }

        override fun getItemCount(): Int {
            return mTopics.size
        }

        override fun onBindViewHolder(holder: TopicViewHolder, position: Int) {
            val topic = mTopics[position]
            holder.bind(topic)
        }

    }
}