package com.lagradost.cloudstream3.ui.home

import android.annotation.SuppressLint
import android.app.Activity
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.HomeCategoriesBinding
import com.lagradost.cloudstream3.databinding.HomeCategoryItemBinding
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import kotlinx.coroutines.Job

/** Every category of a site, like the page for them on the site itself */
class CategoriesDialog(
    private val activity: Activity,
    private val api: MainAPI,
    /** Called with the first page of what was selected */
    private val onOpen: (SiteCategory, SiteCategories.Videos) -> Unit,
) {
    private val binding = HomeCategoriesBinding.inflate(LayoutInflater.from(activity))
    private val dialog = BottomSheetDialog(activity)
    private var all: List<SiteCategory> = emptyList()
    private var shown: List<SiteCategory> = emptyList()
    private var job: Job? = null
    private var isClosed = false

    private inner class Holder(val item: HomeCategoryItemBinding) :
        RecyclerView.ViewHolder(item.root)

    private val adapter: RecyclerView.Adapter<Holder> = object : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            HomeCategoryItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val category = shown[position]
            holder.item.apply {
                categoryName.text = category.name
                categoryCount.isVisible = category.count != null
                categoryCount.text = category.count?.let { SiteCategories.format(it) }
                categoryImage.isVisible = category.image != null
                categoryImage.loadImage(category.image, mapOf("referer" to "${api.mainUrl}/"))
                root.setOnClickListener { open(category) }
                root.setOnLongClickListener {
                    val row = CustomHomeRow(api.name, category.name, category.url)
                    CustomHome.rows = (CustomHome.rows + row).distinctBy { it.label }
                    showToast(activity.getString(R.string.categories_added, category.name))
                    true
                }
            }
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun update() {
        val filter = binding.categoriesFilter.text.toString().trim()
        shown = all.filter { it.name.contains(filter, ignoreCase = true) }
        binding.categoriesTitle.text =
            if (all.isEmpty()) api.name else "${api.name} · ${all.size}"
        adapter.notifyDataSetChanged()
    }

    private fun open(category: SiteCategory) {
        job?.cancel()
        binding.categoriesLoading.isVisible = true
        job = ioSafe {
            val videos = SiteCategories.load(api, category, 1)
            main {
                if (isClosed) return@main
                binding.categoriesLoading.isVisible = false
                if (videos == null) {
                    showToast(R.string.categories_empty)
                } else {
                    dialog.dismissSafe()
                    onOpen(category, videos)
                }
            }
        }
    }

    fun show() {
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.setOnDismissListener {
            isClosed = true
            job?.cancel()
        }
        binding.categoriesList.layoutManager = GridLayoutManager(activity, 2)
        binding.categoriesList.adapter = adapter
        binding.categoriesFilter.doAfterTextChanged { update() }
        update()
        dialog.show()
        binding.root.fillSheet()

        job = ioSafe {
            val categories = SiteCategories.of(api)
            main {
                if (isClosed) return@main
                binding.categoriesLoading.isVisible = false
                binding.categoriesHint.setText(
                    if (categories.isEmpty()) R.string.categories_none else R.string.categories_hint
                )
                all = categories
                update()
            }
        }
    }
}
